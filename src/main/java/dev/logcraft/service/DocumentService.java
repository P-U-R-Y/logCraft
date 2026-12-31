package dev.logcraft.service;

import java.util.ArrayList;
import dev.logcraft.support.NotFoundException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import dev.logcraft.domain.*;
import dev.logcraft.llm.LlmException;
import dev.logcraft.llm.LlmRouter;
import dev.logcraft.llm.LlmTask;
import dev.logcraft.mapper.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 같은 작업 데이터로 목적별 문서를 만든다. 문장마다 근거 작업(W번호)을 붙인다. */
@Service
public class DocumentService {

    private static final Logger log = LoggerFactory.getLogger(DocumentService.class);
    /** 뒤의 숫자가 너무 길면 작업 번호가 아니다 */
    private static final Pattern BLANK = Pattern.compile("(?m)(?<![!\\]])(?!(?<=^ {0,8}[-*+] )\\[[ xX]\\])\\[[^\\[\\]\\n]{1,60}\\](?![(\\[:])");
    private static final Pattern WORK_REF = Pattern.compile("(?<![A-Za-z0-9])W(\\d{1,9})(?!\\d)");

    private final WorkItemMapper items;
    private final CommitMapper commits;
    private final NoteMapper notes;
    private final RepoMapper repos;
    private final DocumentMapper docs;
    private final LlmRouter llm;
    private final ObjectMapper om;
    private final DocumentTypes types;

    public DocumentService(DocumentTypes types, WorkItemMapper items, CommitMapper commits, NoteMapper notes, RepoMapper repos,
                           DocumentMapper docs, LlmRouter llm, ObjectMapper om) {
        this.items = items;
        this.commits = commits;
        this.notes = notes;
        this.repos = repos;
        this.docs = docs;
        this.llm = llm;
        this.om = om;
        this.types = types;
    }

    /**
     * @param focus      강조할 관점 (비우면 영향이 큰 순으로 균형 있게)
     * @param highlightOnly '주요 성과'로 표시한 작업만
     */
    public Document generate(String type, String focus, LocalDate from, LocalDate to,
                             boolean confirmedOnly, boolean highlightOnly) {
        return generate(type, focus, from, to, confirmedOnly, highlightOnly, "ko");
    }

    /** @param lang 문서를 쓸 언어 (ko / en / ja). 작업 기록은 한국어 그대로 두고 문서만 그 언어로 쓴다 */
    public Document generate(String type, String focus, LocalDate from, LocalDate to,
                             boolean confirmedOnly, boolean highlightOnly, String lang) {
        return generate(type, focus, from, to, confirmedOnly, highlightOnly, lang, m -> { });
    }

    /** @param progress 지금 하는 일을 화면에 알리는 곳 */
    public Document generate(String type, String focus, LocalDate from, LocalDate to,
                             boolean confirmedOnly, boolean highlightOnly, String lang, Consumer<String> progress) {
        if (lang != null && !lang.isBlank() && !Document.LANGUAGES.containsKey(lang)) {
            throw new IllegalArgumentException("지원하지 않는 언어입니다: " + lang + " (" + String.join(", ", Document.LANGUAGES.keySet()) + ")");
        }
        String code = Document.normalizeLang(lang);
        if (from != null && to != null && from.isAfter(to)) throw new IllegalArgumentException("기간 시작이 끝보다 늦습니다");
        if (focus != null && focus.length() > 200) throw new IllegalArgumentException("강조할 관점은 200자 안으로 적어 주세요");
        DocumentTypes.Kind kind = types.find(type).orElseThrow(() -> new IllegalArgumentException("알 수 없는 문서 종류: " + type));
        List<WorkItem> ws = items.findInPeriod(from, to, confirmedOnly, highlightOnly);
        if (ws.isEmpty()) {
            throw new IllegalStateException("조건에 맞는 작업이 없습니다. 작업 묶기를 먼저 하거나, '확정한 작업만'·'주요 성과만' 조건을 풀어 보세요.");
        }
        String input = buildInput(ws, kind.external(), from, to);
        String system = types.systemPrompt(kind, focus, Document.LANGUAGES.get(code));
        progress.accept("작업 " + ws.size() + "개로 문서를 쓰고 있습니다");
        LlmRouter.Result res;
        try {
            res = llm.complete(LlmTask.DOCUMENT, system, input);
        } catch (LlmException e) {
            if (e.getClass() != LlmException.class) throw e; // 한도·연결·설정 문제는 양을 줄여도 풀리지 않는다
            throw new LlmException(e.getMessage() + " — 작업 " + ws.size()
                    + "개를 한 번에 썼습니다. 기간을 나누거나 '주요 성과만'을 골라 다시 만들어 보세요", e);
        }

        Document d = new Document();
        d.type = kind.code();
        d.typeLabel = kind.label();
        d.targetRole = focus == null || focus.isBlank() ? null : focus.trim();
        d.periodFrom = from;
        d.periodTo = to;
        d.contentMd = res.text().strip();
        Set<Long> cited = citedIn(d.contentMd, ws);
        // 업무 보고는 한 일이 모두 있어야 한다. AI 가 빠뜨린 작업은 제목만이라도 별첨(맨 끝)에 덧붙인다
        List<WorkItem> left = ws.stream().filter(w -> !cited.contains(w.id)).toList();
        if (DocType.REPORT.equals(kind.code()) && "ko".equals(code) && !cited.isEmpty() && !left.isEmpty()) {
            StringBuilder rest = new StringBuilder("\n\n### 그 밖의 작업\n");
            for (WorkItem w : left) {
                rest.append("- ").append(w.title).append(" (근거: W").append(w.id).append(")\n");
                cited.add(w.id);
            }
            d.contentMd += rest.toString().stripTrailing();
            log.info("문서에서 빠진 작업 {}개를 별첨에 덧붙였습니다", left.size());
        }
        d.title = clipTitle(titleOf(d.contentMd, kind.label() + " " + (from == null ? "전체" : from + " ~ " + to)));
        d.model = res.model();
        d.promptVersion = Prompts.DOCUMENT.label();
        d.lang = code;
        docs.insert(d);

        for (Long id : cited.isEmpty() ? ws.stream().map(w -> w.id).toList() : cited) docs.insertSource(d.id, id);
        return d;
    }

    /** 본문에 근거로 나온 작업 (넘긴 작업 가운데서만) */
    private static Set<Long> citedIn(String content, List<WorkItem> ws) {
        Set<Long> ids = new HashSet<>();
        for (WorkItem w : ws) ids.add(w.id);
        Set<Long> cited = new LinkedHashSet<>();
        Matcher m = WORK_REF.matcher(content);
        while (m.find()) {
            long id = Long.parseLong(m.group(1));
            if (ids.contains(id)) cited.add(id);
        }
        return cited;
    }

    // ------------------------------------------------------------ 조회·저장
    public List<Document> page(int limit, int offset) {
        return docs.findPage(limit, offset);
    }

    public long count() {
        return docs.count();
    }

    public Document require(long id) {
        return NotFoundException.require(docs.find(id), "문서");
    }

    /** 이 문서를 쓸 때 근거로 쓴 작업 (지워진 작업은 빠진다) */
    public List<WorkItem> sources(long id) {
        List<WorkItem> out = new ArrayList<>();
        for (Long wid : docs.sourceIds(id)) {
            WorkItem w = items.find(wid);
            if (w != null) out.add(w);
        }
        return out;
    }

    /**
     * 이 문서의 기간에 한 일 가운데 무엇이 들어가지 않았는지. AI 가 빠뜨려도 문장만 읽어서는 알 수 없으므로 세어서 보여 준다.
     * @param total   기간 안의 작업 수
     * @param omitted 문서에 근거로 나오지 않은 작업 (문서를 만든 뒤 생긴 작업도 포함)
     * @param blanks  입력에 근거가 없어 [전], [다음 기간에 새로 할 일]처럼 비워 둔 칸
     */
    public record Coverage(int total, List<WorkItem> omitted, LooseCommits loose, List<String> blanks) {
        public int included() {
            return total - omitted.size();
        }
    }

    public Coverage coverage(Document d) {
        Set<Long> used = new HashSet<>(docs.sourceIds(d.id));
        List<WorkItem> all = items.findInPeriod(d.periodFrom, d.periodTo, false, false);
        return new Coverage(all.size(), all.stream().filter(w -> !used.contains(w.id)).toList(),
                commits.countLoose(d.periodFrom, d.periodTo), blanks(d.contentMd));
    }

    /** 대괄호로 남은 칸. 링크([글](주소))와 할 일 목록의 체크 칸(- [ ])은 뺀다 */
    static List<String> blanks(String md) {
        List<String> out = new ArrayList<>();
        if (md != null) BLANK.matcher(md).results().forEach(m -> out.add(m.group()));
        return out;
    }

    /** 근거 작업 번호 (지워진 작업 번호도 그대로) */
    public List<Long> sourceIds(long id) {
        return docs.sourceIds(id);
    }

    /** 사용자가 고친 제목·본문 저장 */
    public void save(long id, String title, String contentMd) {
        Document d = require(id);
        if (title == null || title.isBlank()) throw new IllegalArgumentException("제목을 적어 주세요");
        if (title.length() > 300) throw new IllegalArgumentException("제목은 300자 안으로 적어 주세요");
        if (contentMd != null && contentMd.length() > 200_000) throw new IllegalArgumentException("문서가 너무 깁니다 (20만 자 이하)");
        d.title = title.strip();
        d.contentMd = contentMd;
        docs.update(d);
    }

    /**
     * 내보내기에 넣거나 뺀다. 종류·기간·언어가 같으면 같은 파일로 나가므로 하나만 켜 둔다
     * (둘 다 켜져 있으면, 새 문서를 뺐을 때 잊고 있던 예전 문서가 대신 나간다).
     * @return 대신 빠진 예전 문서 수
     */
    @Transactional
    public int setExportable(long id, boolean exportable) {
        require(id);
        int replaced = exportable ? docs.clearExportableTwins(id) : 0;
        docs.setExportable(id, exportable);
        return replaced;
    }

    public void delete(long id) {
        docs.delete(id);
    }

    /** 문서를 쓸 수 있는 언어인지 (화면이 백그라운드 작업을 맡기기 전에 바로 알려 주려고) */
    public String requireLanguage(String lang) {
        if (lang == null || !Document.LANGUAGES.containsKey(lang)) throw new IllegalArgumentException("지원하지 않는 언어입니다: " + lang);
        return lang;
    }

    /** 이 문서를 그 언어로 옮길 수 있는지: 있는 문서이고, 지원하는 언어이며, 지금 언어와 달라야 한다 */
    public void checkTranslatable(long id, String lang) {
        Document src = require(id);
        if (lang == null || !Document.LANGUAGES.containsKey(lang) || lang.equals(Document.normalizeLang(src.lang))) {
            throw new IllegalArgumentException("옮길 언어를 다시 골라 주세요");
        }
    }

    /**
     * 이미 만든 문서를 다른 언어로 옮긴 새 문서를 만든다. 원본은 그대로 둔다.
     * 작업 기록에서 다시 쓰지 않고 지금 문서(직접 고친 내용 포함)를 옮기므로, 검토한 문장이 그대로 이어진다.
     */
    public Document translate(long id, String lang) {
        Document src = NotFoundException.require(docs.find(id), "문서");
        if (!Document.LANGUAGES.containsKey(lang)) throw new IllegalArgumentException("지원하지 않는 언어입니다: " + lang);
        if (lang.equals(Document.normalizeLang(src.lang))) throw new IllegalArgumentException("이미 " + src.langLabel() + " 문서입니다");
        if (src.contentMd == null || src.contentMd.isBlank()) throw new IllegalStateException("내용이 비어 있어 옮길 수 없습니다");
        String system = Prompts.TRANSLATE_DOCUMENT.text().replace("{{language}}", Document.LANGUAGES.get(lang));
        LlmRouter.Result res = llm.complete(LlmTask.DOCUMENT, system, src.contentMd);

        Document d = new Document();
        d.type = src.type;
        d.typeLabel = src.typeLabel;
        d.targetRole = src.targetRole;
        d.periodFrom = src.periodFrom;
        d.periodTo = src.periodTo;
        d.contentMd = res.text().strip();
        d.title = clipTitle(titleOf(d.contentMd, src.title + " (" + Document.LANGUAGES.get(lang) + ")"));
        d.model = res.model();
        d.promptVersion = Prompts.TRANSLATE_DOCUMENT.label();
        d.lang = lang;
        docs.insert(d);
        for (Long wid : docs.sourceIds(id)) docs.insertSource(d.id, wid);
        return d;
    }

    String buildInput(List<WorkItem> ws, boolean external, LocalDate from, LocalDate to) {
        Map<Long, Repo> repoCache = new HashMap<>();
        StringBuilder sb = new StringBuilder();
        sb.append("대상 기간: ").append(from == null ? "전체" : from + " ~ " + to).append("\n");
        if (external) sb.append("(외부용 문서: 프로젝트는 '외부용 이름'으로, 고객사는 일반화해서 쓸 것)\n");
        sb.append("\n");
        for (WorkItem w : ws) {
            Repo r = repoCache.computeIfAbsent(w.repositoryId, repos::find);
            sb.append("## [W").append(w.id).append("] ").append(w.title).append('\n');
            sb.append("- 프로젝트: ").append(nz(r.projectName, r.name))
                    .append(" / 외부용 이름: ").append(r.exportName);
            if (r.clientName != null && !r.clientName.isBlank()) sb.append(" / 고객사: ").append(r.clientName);
            if (r.myRole != null && !r.myRole.isBlank()) sb.append(" / 내 역할: ").append(r.myRole);
            sb.append('\n');
            if (w.startedAt != null) sb.append("- 기간: ").append(w.startedAt.toLocalDate()).append(" ~ ").append(w.endedAt.toLocalDate()).append('\n');
            sb.append("- 상태: ").append(w.isConfirmed() ? "확정" : "초안")
                    .append(" / 영향: ").append(nz(w.impact, "-"))
                    .append(" / 주요 성과: ").append(w.resumeCandidate ? "예" : "아니오")
                    .append(" / 커밋 ").append(w.commitCount).append("개\n");
            if (w.problem != null) sb.append("- 문제: ").append(w.problem).append('\n');
            if (w.solution != null) sb.append("- 해결: ").append(w.solution).append('\n');
            if (w.result != null) sb.append("- 결과: ").append(w.result).append('\n');
            sb.append("- 기술: ").append(techList(w.techStack)).append('\n');
            for (WorkItemNote n : notes.findByWorkItem(w.id)) {
                if (n.isAnswered()) sb.append("- 사용자 메모: ").append(n.question).append(" → ").append(n.answer).append('\n');
            }
            int k = 0;
            for (CommitLog c : commits.findByWorkItem(w.id)) {
                if (c.draft != null && k++ < 3) sb.append("- 커밋 문장 초안: ").append(c.draft).append('\n');
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    String techList(String json) {
        try {
            List<String> l = new ArrayList<>();
            for (JsonNode n : om.readTree(json == null ? "[]" : json)) l.add(n.asString(""));
            return l.isEmpty() ? "-" : String.join(", ", l);
        } catch (Exception e) {
            return "-";
        }
    }

    private static String clipTitle(String t) {
        return t.length() > 300 ? t.substring(0, 300) : t;
    }

    static String titleOf(String md, String fallback) {
        for (String line : md.split("\n")) {
            String t = line.trim();
            if (t.startsWith("# ")) return t.substring(2).trim();
        }
        return fallback;
    }

    private static String nz(String s, String d) {
        return s == null || s.isBlank() ? d : s;
    }
}
