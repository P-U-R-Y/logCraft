package dev.logcraft.service;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import dev.logcraft.support.FailureLog;
import dev.logcraft.support.NotFoundException;
import dev.logcraft.domain.Status;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import dev.logcraft.domain.CommitLog;
import dev.logcraft.domain.WorkItem;
import dev.logcraft.domain.WorkItemNote;
import dev.logcraft.llm.JsonExtractor;
import dev.logcraft.llm.LlmRouter;
import dev.logcraft.llm.LlmTask;
import dev.logcraft.mapper.CommitMapper;
import dev.logcraft.mapper.NoteMapper;
import dev.logcraft.mapper.WorkItemMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.function.BooleanSupplier;

/** 커밋을 작업 단위로 묶고, 작업 요약과 보강 질문을 만든다. */
@Service
public class WorkItemService {

    private static final Logger log = LoggerFactory.getLogger(WorkItemService.class);
    private static final int CHUNK = 50;

    private final WorkItemMapper items;
    private final CommitMapper commits;
    private final EffectRecorder effect;
    private final NoteMapper notes;
    private final LlmRouter llm;
    private final ObjectMapper om;
    private final TransactionTemplate tx;

    public WorkItemService(WorkItemMapper items, CommitMapper commits, NoteMapper notes, LlmRouter llm, ObjectMapper om,
                           PlatformTransactionManager txManager,
                           EffectRecorder effect) {
        this.effect = effect;
        this.tx = new TransactionTemplate(txManager);
        this.items = items;
        this.commits = commits;
        this.notes = notes;
        this.llm = llm;
        this.om = om;
    }

    /** 아직 묶이지 않은 커밋으로 작업 후보를 만든다. 만든 작업 ID 목록을 돌려준다. */
    // ------------------------------------------------------------ 조회 (화면용)
    /** 작업 목록 한 쪽과 조건에 맞는 전체 개수 */
    public List<WorkItem> page(Long repoId, String status, String q, int limit, int offset) {
        return items.listPage(repoId, status, RepoService.like(q), limit, offset);
    }

    public long count(Long repoId, String status, String q) {
        return items.count(repoId, status, RepoService.like(q));
    }

    /** 목록에서 이 작업 다음에 오는 초안. 끝이면 처음으로 돌아가고, 다른 초안이 없으면 null */
    public Long nextDraft(long after) {
        List<Long> order = items.draftOrder(after);
        return order.size() < 2 ? null : order.get((order.indexOf(after) + 1) % order.size());
    }

    public WorkItem require(long id) {
        return NotFoundException.require(items.find(id), "작업 W" + id);
    }

    /** 상세 화면을 열었다 */
    public void opened(long id) {
        items.markReviewed(id);
    }

    /** 없으면 null (진행 표시 이름처럼 없어도 되는 곳) */
    public WorkItem find(long id) {
        return items.find(id);
    }

    public List<CommitLog> commitsOf(long id) {
        return commits.findByWorkItem(id);
    }

    public List<WorkItemNote> notesOf(long id) {
        return notes.findByWorkItem(id);
    }

    /** 아직 답하지 않은 보강 질문 */
    public List<WorkItemNote> openQuestions() {
        return notes.findOpen();
    }

    /** 답할 질문이 남은 작업과 그 질문들 (한 쪽) */
    public Map<Long, List<WorkItemNote>> openQuestions(int limit, int offset) {
        Map<Long, List<WorkItemNote>> out = new LinkedHashMap<>();
        for (Long id : notes.itemsWithOpen(limit, offset)) out.put(id, new ArrayList<>());
        for (WorkItemNote n : notes.findOpen()) {
            List<WorkItemNote> of = out.get(n.workItemId);
            if (of != null) of.add(n);
        }
        return out;
    }

    public long countItemsWithQuestions() {
        return notes.countItemsWithOpen();
    }

    /** 모르는 질문을 끝낸다. 질문은 남겨 두어 다시 요약할 때 같은 것을 또 묻지 않는다 */
    public int dismiss(long noteId) {
        return notes.dismiss(noteId);
    }

    public List<Long> suggest(long repoId, boolean summarize) {
        return suggest(repoId, summarize, null);
    }

    /** 진행 상황을 알리면서 묶는다 (백그라운드 작업용). progress 는 null 이어도 된다 */
    public List<Long> suggest(long repoId, boolean summarize, JobService.Progress progress) {
        return suggest(repoId, commits.findUngrouped(repoId), summarize, progress, false, () -> false);
    }

    /** 묶이지 않은 분석 완료 커밋 (오래된 순) */
    public List<CommitLog> ungrouped(long repoId) {
        return commits.findUngrouped(repoId);
    }

    /** 묶기만 하고 요약하지 못한 초안 */
    public List<Long> unsummarized() {
        return items.findUnsummarized();
    }

    /** 자동 묶기: 한 번에 한 묶음(50개)만, 한도에 걸리면 요약을 멈춘다 (남은 요약은 다음 차례에 이어 한다) */
    public List<Long> suggestAutomatically(long repoId, JobService.Progress progress, BooleanSupplier stop) {
        List<CommitLog> l = commits.findUngrouped(repoId);
        return suggest(repoId, l.subList(0, Math.min(CHUNK, l.size())), true, progress, true, stop);
    }

    /** @param stop 자동 실행이면 한도를 보는 조건, 직접 누른 것이면 늘 false */
    private List<Long> suggest(long repoId, List<CommitLog> ungrouped, boolean summarize, JobService.Progress progress,
                               boolean automatic, BooleanSupplier stop) {
        List<Long> created = new ArrayList<>();
        int chunks = (ungrouped.size() + CHUNK - 1) / CHUNK;
        if (progress != null) progress.total(chunks + (summarize ? Math.max(1, ungrouped.size() / 3) : 0));
        for (int i = 0; i < ungrouped.size(); i += CHUNK) {
            List<CommitLog> chunk = ungrouped.subList(i, Math.min(ungrouped.size(), i + CHUNK));
            for (Long id : groupChunk(repoId, chunk, automatic)) if (!created.contains(id)) created.add(id);
            if (progress != null) progress.step("커밋 " + Math.min(ungrouped.size(), i + CHUNK) + "/" + ungrouped.size() + "개 묶음");
        }
        if (summarize) {
            if (progress != null) progress.total(chunks + created.size());
            int k = 0;
            for (Long id : created) {
                if (stop.getAsBoolean()) break;
                try {
                    summarize(id, automatic);
                } catch (Exception e) {
                    FailureLog.warn(log, "작업 W" + id + " 요약 실패", e);
                }
                if (progress != null) progress.step("작업 요약 " + (++k) + "/" + created.size());
            }
        }
        return created;
    }

    /** 묶어서 만들거나 이어 붙인 작업 번호 */
    private List<Long> groupChunk(long repoId, List<CommitLog> chunk, boolean automatic) {
        Map<String, CommitLog> byHash = new LinkedHashMap<>();
        StringBuilder sb = new StringBuilder();
        // 며칠에 걸친 일이 날마다 다른 작업으로 쪼개지지 않게, 최근 초안을 함께 보여 주고 이어 넣게 한다
        Map<String, WorkItem> open = new LinkedHashMap<>();
        for (WorkItem w : items.findOpenDrafts(repoId, chunk.get(0).committedAt.minusDays(14))) open.put("W" + w.id, w);
        if (!open.isEmpty()) {
            sb.append("이미 있는 작업:\n");
            open.forEach((no, w) -> {
                Set<String> branches = new LinkedHashSet<>();
                for (CommitLog c : commits.findByWorkItem(w.id)) if (c.branch != null) branches.add(c.branch);
                sb.append("[").append(no).append("] ").append(w.title).append(" | ").append(w.startedAt.toLocalDate()).append(" ~ ")
                        .append(w.endedAt.toLocalDate()).append(" | 브랜치: ").append(branches.isEmpty() ? "-" : String.join(", ", branches)).append('\n');
            });
            sb.append('\n');
        }
        sb.append("커밋 목록 (오래된 순):\n");
        for (CommitLog c : chunk) {
            byHash.put(c.hash, c);
            sb.append("[").append(c.hash).append("] ")
                    .append(c.committedAt.toLocalDate()).append(" | 브랜치: ").append(c.branch == null ? "-" : c.branch)
                    .append(" | ").append(c.firstLine())
                    .append(" | 요약: ").append(oneLine(c.summary))
                    .append(" | 경로: ").append(topDirs(c.files)).append('\n');
        }
        LlmRouter.Result res = llm.complete(LlmTask.WORK_GROUPING, Prompts.WORK_GROUPING.text(), sb.toString(), automatic);
        JsonNode j = JsonExtractor.extract(om, res.text());

        Set<String> used = new HashSet<>();
        List<Long> created = new ArrayList<>();
        for (JsonNode g : j.path("groups")) {
            List<String> hashes = new ArrayList<>();
            for (JsonNode h : g.path("hashes")) {
                String hash = h.asString("");
                if (byHash.containsKey(hash) && used.add(hash)) hashes.add(hash);
            }
            if (hashes.isEmpty()) continue;
            WorkItem existing = open.get(String.valueOf(JsonExtractor.textOrNull(g, "work")).trim());
            if (existing != null) {
                append(existing.id, hashes);
                created.add(existing.id);
                continue;
            }
            String title = Optional.ofNullable(JsonExtractor.textOrNull(g, "title"))
                    .orElse(byHash.get(hashes.get(0)).firstLine());
            created.add(createItem(repoId, title, hashes));
        }
        // 모델이 빠뜨린 커밋은 혼자 작업이 된다
        for (CommitLog c : chunk) {
            if (!used.contains(c.hash)) created.add(createItem(repoId, c.firstLine(), List.of(c.hash)));
        }
        return created;
    }

    private void append(long id, List<String> hashes) {
        tx.executeWithoutResult(status -> {
            commits.assign(hashes, id);
            items.recomputePeriod(id);
        });
    }

    /** 작업 만들기 + 커밋 연결을 한 트랜잭션으로 (같은 클래스 안에서 부르므로 @Transactional 대신 직접 묶는다) */
    long createItem(long repoId, String title, List<String> hashes) {
        Long id = tx.execute(status -> {
            WorkItem w = new WorkItem();
            w.repositoryId = repoId;
            w.title = title.length() > 290 ? title.substring(0, 290) : title;
            items.insert(w);
            commits.assign(hashes, w.id);
            items.recomputePeriod(w.id);
            return w.id;
        });
        return id == null ? -1 : id;
    }

    /** 작업 요약(문제/해결/결과/기술/영향)과 보강 질문을 만든다. 사용자가 답한 메모를 반영한다. */
    public void summarize(long id) {
        summarize(id, false);
    }

    /** @param automatic 자동 묶기가 부른 것이면 true (하루 한도에 셈) */
    public void summarize(long id, boolean automatic) {
        WorkItem w = NotFoundException.require(items.find(id), "작업 W" + id);
        List<CommitLog> cs = commits.findByWorkItem(id);
        List<WorkItemNote> ns = notes.findByWorkItem(id);

        StringBuilder sb = new StringBuilder();
        sb.append("작업 제목: ").append(w.title).append("\n저장소: ").append(w.repoName);
        if (w.startedAt != null) sb.append("\n기간: ").append(w.startedAt.toLocalDate()).append(" ~ ").append(w.endedAt.toLocalDate());
        sb.append("\n\n## 커밋 분석\n");
        for (CommitLog c : cs) {
            sb.append("### ").append(c.shortHash()).append(" ").append(c.committedAt.toLocalDate()).append('\n');
            sb.append("메시지: ").append(c.message).append('\n');
            if (c.summary != null) sb.append("요약: ").append(c.summary).append('\n');
            if (c.analysis != null) sb.append("분석: ").append(c.analysis).append('\n');
        }
        sb.append("\n## 사용자 메모 (질문과 답)\n");
        boolean any = false;
        for (WorkItemNote n : ns) {
            sb.append("- 질문: ").append(n.question).append(" / 답: ").append(n.isAnswered() ? n.answer : n.isOpen() ? "(아직 답 없음)" : "(모름. 다시 묻지 말 것)").append('\n');
            any = true;
        }
        if (!any) sb.append("(없음)\n");

        LlmRouter.Result res = llm.complete(LlmTask.WORK_SUMMARY, Prompts.WORK_SUMMARY.text(), sb.toString(), automatic);
        JsonNode j = JsonExtractor.extract(om, res.text());
        w.problem = JsonExtractor.textOrNull(j, "problem");
        w.solution = JsonExtractor.textOrNull(j, "solution");
        w.result = JsonExtractor.textOrNull(j, "result");
        w.techStack = array(j.get("tech_stack"));
        w.impact = normalizeImpact(JsonExtractor.textOrNull(j, "impact"));
        w.model = res.model();
        w.promptVersion = Prompts.WORK_SUMMARY.label();
        items.updateSummary(w);

        // 새 질문은 기존 질문과 겹치지 않을 때만, 열린 질문이 3개를 넘지 않게
        Set<String> existing = new HashSet<>();
        long open = 0;
        for (WorkItemNote n : ns) {
            existing.add(norm(n.question));
            if (n.isOpen()) open++;
        }
        for (JsonNode q : j.path("questions")) {
            String text = q.asString("").trim();
            if (text.isEmpty() || existing.contains(norm(text)) || open >= 3) continue;
            WorkItemNote n = new WorkItemNote();
            n.workItemId = id;
            n.question = text;
            notes.insert(n);
            existing.add(norm(text));
            open++;
        }
        if (j.path("resume_candidate").asBoolean(false) && !w.resumeCandidate) {
            w.resumeCandidate = true;
            items.updateEditable(w);
        }
    }

    public void updateEditable(WorkItem form) {
        WorkItem w = NotFoundException.require(items.find(form.id), "작업 W" + form.id);
        if (form.title == null || form.title.isBlank()) throw new IllegalArgumentException("작업 제목을 적어 주세요");
        if (form.title.length() > 290) throw new IllegalArgumentException("작업 제목은 290자 안으로 적어 주세요");
        // 화면은 모든 칸을 보낸다(빈 칸은 ""). JSON API 는 일부만 보낼 수 있으니, 보내지 않은 칸(null)은 그대로 둔다.
        // (예전에는 null 로 덮어써서 tech_stack NOT NULL 위반으로 500 이 났다)
        w.title = form.title;
        if (form.problem != null) w.problem = blankToNull(form.problem);
        if (form.solution != null) w.solution = blankToNull(form.solution);
        if (form.result != null) w.result = blankToNull(form.result);
        if (form.techStack != null) w.techStack = form.techStack;
        if (form.impact != null) w.impact = blankToNull(form.impact);
        w.resumeCandidate = form.resumeCandidate;
        w.exportable = form.exportable;
        items.updateEditable(w);
        items.markEdited(w.id);
    }

    /** 쉼표로 구분한 기술 목록 → JSON 배열 */
    public String techCsvToJson(String csv) {
        ArrayNode a = om.createArrayNode();
        if (csv != null) for (String s : csv.split(",")) if (!s.isBlank()) a.add(s.trim());
        return a.toString();
    }

    /** 작업 목록에서 여러 개를 골라 한 번에 바꾸기 */
    public int bulk(String action, List<Long> ids) {
        if (ids == null || ids.isEmpty()) throw new IllegalArgumentException("작업을 하나 이상 고르세요");
        return switch (action) {
            case "confirm" -> items.setFlag("status", Status.Work.CONFIRMED, ids);
            case "draft" -> items.setFlag("status", Status.Work.DRAFT, ids);
            case "resume-on" -> items.setFlag("resume_candidate", true, ids);
            case "resume-off" -> items.setFlag("resume_candidate", false, ids);
            case "export-on" -> items.setFlag("exportable", true, ids);
            case "export-off" -> items.setFlag("exportable", false, ids);
            default -> throw new IllegalArgumentException("알 수 없는 작업: " + action);
        };
    }

    public void setConfirmed(long id, boolean confirmed) {
        items.setStatus(id, confirmed ? Status.Work.CONFIRMED : Status.Work.DRAFT);
    }

    /**
     * 고른 작업을 하나로 합친다. 확정·답·직접 고친 내용이 있는 작업으로 모으고, 없으면 맨 위 작업으로 모은다
     * (squash 병합 뒤 새로 생긴 초안이 목록 위에 있어도, 직접 확정한 작업이 지워지지 않게).
     * @return 남은 작업 번호
     */
    @Transactional
    public long merge(List<Long> ids) {
        long target = ids.stream().filter(items::hasUserWork).findFirst().orElse(ids.get(0));
        merge(target, ids);
        return target;
    }

    @Transactional
    public void merge(long targetId, List<Long> others) {
        for (Long o : others) {
            if (o == targetId) continue;
            commits.moveWorkItem(o, targetId);
            notes.move(o, targetId);
            items.delete(o);
        }
        // 병합된 새 커밋이 들어왔으면 사라진 커밋은 연결을 끊는다 (같은 일이 두 번 세어지지 않게)
        commits.unlinkReplacedIfLive(targetId);
        items.recomputePeriod(targetId);
        items.markEdited(targetId);
    }

    @Transactional
    public void detachCommit(long workItemId, String hash) {
        // 마지막 커밋을 빼면 작업이 지워진다: 답·확정·고친 내용이 있으면 말없이 지우지 않는다
        List<CommitLog> linked = commits.findByWorkItem(workItemId);
        if (linked.size() == 1 && linked.get(0).hash.equals(hash) && items.hasUserWork(workItemId)) {
            throw new IllegalStateException("마지막 커밋을 빼면 직접 남긴 내용까지 지워집니다. 정말 지우려면 아래 '작업 삭제'를 누르세요");
        }
        commits.unassign(hash);
        if (commits.findByWorkItem(workItemId).isEmpty()) items.delete(workItemId);
        else items.recomputePeriod(workItemId);
    }

    /** 사용자가 지운다. AI 초안을 쓰지 못해 지운 것도 효과에 센다 */
    @Transactional
    public void delete(long id) {
        effect.draftRemoved(id);
        items.delete(id);
    }

    public void answer(long noteId, String answer) {
        if (answer != null && answer.length() > 4000) throw new IllegalArgumentException("답은 4000자 안으로 적어 주세요");
        notes.answer(noteId, answer == null ? "" : answer.trim());
    }

    public void addMemo(long workItemId, String memo) {
        if (memo == null || memo.isBlank()) throw new IllegalArgumentException("메모 내용을 적어 주세요");
        if (memo.length() > 4000) throw new IllegalArgumentException("메모는 4000자 안으로 적어 주세요");
        WorkItemNote n = new WorkItemNote();
        n.workItemId = workItemId;
        n.question = "직접 남긴 메모";
        n.answer = memo.trim();
        notes.insert(n);
    }

    public void deleteNote(long noteId) {
        notes.delete(noteId);
    }

    private String array(JsonNode n) {
        ArrayNode a = om.createArrayNode();
        if (n != null && n.isArray()) n.forEach(x -> {
            if (!x.asString("").isBlank()) a.add(x.asString("").trim());
        });
        return a.toString();
    }

    private String topDirs(String filesJson) {
        try {
            Set<String> dirs = new LinkedHashSet<>();
            for (JsonNode f : om.readTree(filesJson == null ? "[]" : filesJson)) {
                String p = f.path("path").asString("");
                int idx = p.lastIndexOf('/');
                dirs.add(idx > 0 ? p.substring(0, idx) : p);
                if (dirs.size() >= 3) break;
            }
            return String.join(", ", dirs);
        } catch (Exception e) {
            return "-";
        }
    }

    private static String oneLine(String s) {
        if (s == null) return "-";
        String t = s.replace('\n', ' ');
        return t.length() > 160 ? t.substring(0, 160) + "…" : t;
    }

    private static String norm(String s) {
        return s == null ? "" : s.replaceAll("\\s+", "").toLowerCase();
    }

    /** 상 / 중 / 하 만 (DB 칸이 짧고, 화면 표시도 이 셋을 기준으로 한다) */
    static String normalizeImpact(String v) {
        if (v == null) return null;
        String s = v.replace(" ", "");
        return s.startsWith("상") ? "상" : s.startsWith("중") ? "중" : s.startsWith("하") ? "하" : null;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
