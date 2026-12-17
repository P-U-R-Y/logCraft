package dev.careerlog.web;

import dev.careerlog.config.AppProperties;
import dev.careerlog.domain.*;
import dev.careerlog.llm.ClaudeCliEngine;
import dev.careerlog.llm.LlmRouter;
import dev.careerlog.llm.LlmTask;
import dev.careerlog.mapper.*;
import dev.careerlog.service.*;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.util.*;

@Controller
public class PageController {

    private final RepoMapper repos;
    private final CommitMapper commits;
    private final WorkItemMapper items;
    private final NoteMapper notes;
    private final DocumentMapper docs;
    private final SettingsMapper settings;
    private final RepoService repoService;
    private final ScanService scanService;
    private final AnalysisService analysis;
    private final WorkItemService workItems;
    private final DocumentService documents;
    private final AssistantService assistant;
    private final ExportService export;
    private final LlmRouter llm;
    private final Markdown md;
    private final AppProperties app;
    private final ClaudeCliEngine claudeCli;
    private final UsageService usage;
    private final SetupService setup;
    private final JobService jobs;
    private final dev.careerlog.config.RuntimeConfig cfg;
    private final BackupService backup;

    public PageController(dev.careerlog.config.RuntimeConfig cfg, BackupService backup, JobService jobs, SetupService setup, UsageService usage, ClaudeCliEngine claudeCli, RepoMapper repos, CommitMapper commits, WorkItemMapper items, NoteMapper notes,
                          DocumentMapper docs, SettingsMapper settings, RepoService repoService, ScanService scanService,
                          AnalysisService analysis, WorkItemService workItems, DocumentService documents,
                          AssistantService assistant, ExportService export, LlmRouter llm, Markdown md, AppProperties app) {
        this.repos = repos;
        this.commits = commits;
        this.items = items;
        this.notes = notes;
        this.docs = docs;
        this.settings = settings;
        this.repoService = repoService;
        this.scanService = scanService;
        this.analysis = analysis;
        this.workItems = workItems;
        this.documents = documents;
        this.assistant = assistant;
        this.export = export;
        this.llm = llm;
        this.md = md;
        this.app = app;
        this.claudeCli = claudeCli;
        this.usage = usage;
        this.setup = setup;
        this.jobs = jobs;
        this.cfg = cfg;
        this.backup = backup;
    }

    /** 모든 화면 상단에 LLM 연결 문제를 띄운다 */
    @ModelAttribute("engineError")
    public String engineError() {
        return analysis.lastEngineError();
    }

    interface Action {
        String run() throws Exception;
    }

    private String act(RedirectAttributes ra, String redirect, Action a) {
        try {
            String msg = a.run();
            if (msg != null) ra.addFlashAttribute("ok", msg);
        } catch (Exception e) {
            ra.addFlashAttribute("error", e.getMessage() == null ? e.toString() : e.getMessage());
        }
        return "redirect:" + redirect;
    }

    // ------------------------------------------------------------------ AI 비서
    @GetMapping("/")
    public String home(Model m) {
        List<AssistantMessage> history = assistant.history();
        history.forEach(x -> x.html = md.html(x.content));
        m.addAttribute("history", history);
        Map<String, Long> counts = new HashMap<>();
        for (Map<String, Object> row : commits.countByStatus()) {
            counts.put(String.valueOf(row.get("status")), ((Number) row.get("cnt")).longValue());
        }
        m.addAttribute("counts", counts);
        m.addAttribute("repoCount", repos.findAll().size());
        m.addAttribute("itemCount", items.count(null, null));
        m.addAttribute("emails", settings.authorEmails());
        m.addAttribute("engine", llm.describe());
        m.addAttribute("openQuestions", notes.findOpen().size());
        m.addAttribute("autoToday", usage.automaticCallsToday());
        m.addAttribute("autoLimit", usage.settings().dailyAutoLimit());
        m.addAttribute("autoBlocked", usage.automaticBlockedReason());
        m.addAttribute("manualPaused", usage.isManuallyPaused());
        m.addAttribute("page", "home");
        return "assistant";
    }

    @PostMapping("/assistant/ask")
    public String ask(@RequestParam String question,
                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                      RedirectAttributes ra) {
        return act(ra, "/", () -> {
            assistant.ask(question, from, to);
            return null;
        });
    }

    @PostMapping("/assistant/clear")
    public String clear(RedirectAttributes ra) {
        return act(ra, "/", () -> {
            assistant.clear();
            return "대화를 지웠습니다";
        });
    }

    // ------------------------------------------------------------------ 저장소
    @GetMapping("/repos")
    public String repos(@RequestParam(required = false) String discover, Model m) {
        List<Repo> all = repos.findAll();
        m.addAttribute("repos", all);
        Map<Long, Integer> skipped = new HashMap<>();
        for (Repo r : all) skipped.put(r.id, commits.countSkippedByDate(r.id));
        m.addAttribute("skipped", skipped);
        m.addAttribute("emails", settings.authorEmails());
        m.addAttribute("exportPath", cfg.exportPath());
        m.addAttribute("commonParents", setup.commonParents());
        m.addAttribute("discover", discover == null ? "" : discover);
        if (discover != null && !discover.isBlank()) {
            try {
                m.addAttribute("found", setup.discover(discover));
            } catch (Exception e) {
                m.addAttribute("error", e.getMessage());
            }
        }
        if (settings.authorEmails().isEmpty()) m.addAttribute("emailSuggestions", setup.suggestEmails());
        m.addAttribute("page", "repos");
        return "repos";
    }

    @PostMapping("/repos/bulk")
    public String registerBulk(@RequestParam(name = "paths", required = false) List<String> paths,
                               @RequestParam(defaultValue = "false") boolean installHook,
                               @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate backfillFrom,
                               RedirectAttributes ra) {
        if (paths == null || paths.isEmpty()) {
            ra.addFlashAttribute("error", "등록할 저장소를 고르세요");
            return "redirect:/repos";
        }
        return act(ra, "/repos", () -> {
            SetupService.BulkResult r = setup.registerAll(paths, installHook, backfillFrom);
            for (Long id : r.registeredIds()) scanService.scanAndAnalyzeAsync(id);
            String msg = "저장소 " + r.registered() + "개를 등록했습니다. 백그라운드에서 스캔합니다.";
            if (r.autoEmail() != null) msg += " 본인 이메일로 " + r.autoEmail() + " 을(를) 등록했습니다 (설정에서 바꿀 수 있어요).";
            if (!r.errors().isEmpty()) msg += " 실패: " + String.join(" / ", r.errors());
            return msg;
        });
    }

    @PostMapping("/repos/{id}/skip")
    public String skipBefore(@PathVariable long id,
                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate before,
                             RedirectAttributes ra) {
        return act(ra, "/repos", () -> "대기 커밋 " + setup.skipBefore(id, before) + "개를 건너뛰었습니다. 앞으로 " + before
                + " 이후 커밋만 분석합니다");
    }

    @PostMapping("/repos/{id}/unskip")
    public String unskip(@PathVariable long id, RedirectAttributes ra) {
        return act(ra, "/repos", () -> {
            int n = setup.unskip(id);
            scanService.scanAndAnalyzeAsync(id);
            return "건너뛴 커밋 " + n + "개를 다시 분석 대기로 돌렸습니다. 과거 커밋도 다시 모읍니다";
        });
    }

    @PostMapping("/repos")
    public String register(@ModelAttribute RepoForm f, RedirectAttributes ra) {
        return act(ra, "/repos", () -> {
            Repo r = f.toRepo();
            repoService.register(r);
            String hook = f.installHook ? " / " + repoService.installHook(r.id) : "";
            String auto = setup.autoRegisterEmail(r.localPath);
            scanService.scanAndAnalyzeAsync(r.id);
            return "등록했습니다: " + r.name + hook + " — 백그라운드에서 스캔을 시작합니다"
                    + (auto == null ? "" : ". 본인 이메일로 " + auto + " 을(를) 등록했습니다");
        });
    }

    @PostMapping("/repos/{id}/update")
    public String updateRepo(@PathVariable long id, @ModelAttribute RepoForm f, RedirectAttributes ra) {
        return act(ra, "/repos", () -> {
            Repo r = f.toRepo();
            r.id = id;
            r.active = repos.find(id).active;
            repoService.update(r);
            return "저장했습니다";
        });
    }

    @PostMapping("/repos/{id}/scan")
    public String scan(@PathVariable long id, RedirectAttributes ra) {
        return act(ra, "/repos", () -> scanService.scan(id).message());
    }

    @PostMapping("/repos/{id}/hook")
    public String hook(@PathVariable long id, RedirectAttributes ra) {
        return act(ra, "/repos", () -> repoService.installHook(id));
    }

    @PostMapping("/repos/{id}/unhook")
    public String unhook(@PathVariable long id, RedirectAttributes ra) {
        return act(ra, "/repos", () -> {
            repoService.uninstallHook(id);
            return "훅을 제거했습니다";
        });
    }

    @PostMapping("/repos/{id}/toggle")
    public String toggle(@PathVariable long id, RedirectAttributes ra) {
        return act(ra, "/repos", () -> {
            Repo r = repos.find(id);
            repos.setActive(id, !r.active);
            return r.active ? "비활성화했습니다" : "활성화했습니다";
        });
    }

    @PostMapping("/repos/{id}/delete")
    public String deleteRepo(@PathVariable long id, RedirectAttributes ra) {
        return act(ra, "/repos", () -> {
            try {
                repoService.uninstallHook(id);
            } catch (Exception ignore) {
            }
            repos.delete(id);
            return "저장소와 그 분석 기록을 지웠습니다";
        });
    }

    // ------------------------------------------------------------------ 타임라인
    @GetMapping("/timeline")
    public String timeline(@RequestParam(required = false) Long repoId,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                           @RequestParam(required = false) String category,
                           @RequestParam(required = false) String resumeValue,
                           @RequestParam(required = false) String status,
                           @RequestParam(required = false) String q,
                           @RequestParam(required = false) Integer page,
                           Model m) {
        int pg = Page.clamp(page), size = 30;
        long total = commits.countSearch(repoId, from, to, category, resumeValue, status, q);
        Page<CommitLog> result = new Page<>(commits.search(repoId, from, to, category, resumeValue, status, q,
                size, Page.offset(pg, size)), pg, size, total);
        m.addAttribute("pg", result);
        m.addAttribute("commits", result.items());
        m.addAttribute("repos", repos.findAll());
        m.addAttribute("f", Map.of("repoId", repoId == null ? "" : repoId, "from", from == null ? "" : from,
                "to", to == null ? "" : to, "category", nz(category), "resumeValue", nz(resumeValue),
                "status", nz(status), "q", nz(q)));
        m.addAttribute("running", analysis.isRunning());
        m.addAttribute("page", "timeline");
        return "timeline";
    }

    @PostMapping("/analysis/run")
    public String runAnalysis(RedirectAttributes ra) {
        // 한 번에 최대 50개까지 분석하므로 화면을 붙잡지 않게 백그라운드에서 돌린다
        jobs.submit("대기 커밋 지금 분석", p -> {
            p.total(1);
            p.resultUrl("/timeline");
            int n = analysis.processPending(false);
            p.step("완료");
            return "커밋 " + n + "개를 분석했습니다 (직접 실행은 하루 한도에 세지 않습니다)";
        });
        ra.addFlashAttribute("ok", "백그라운드에서 대기 커밋을 분석합니다. 진행 상황은 화면 오른쪽 아래에 보입니다");
        return "redirect:/timeline";
    }

    @PostMapping("/analysis/retry-failed")
    public String retryFailed(RedirectAttributes ra) {
        return act(ra, "/timeline", () -> "실패한 커밋 " + analysis.retryAllFailed() + "개를 다시 분석 대기로 돌렸습니다");
    }

    @PostMapping("/commits/{hash}/reanalyze")
    public String reanalyze(@PathVariable String hash, RedirectAttributes ra) {
        return act(ra, "/timeline", () -> analysis.analyzeNow(hash) ? "다시 분석했습니다" : "분석에 실패했습니다. 오류 내용을 확인하세요");
    }

    // ------------------------------------------------------------------ 작업
    @GetMapping("/work-items")
    public String workItems(@RequestParam(required = false) Long repoId, @RequestParam(required = false) String status,
                            @RequestParam(required = false) Integer page, Model m) {
        int pg = Page.clamp(page), size = 20;
        Page<WorkItem> result = new Page<>(items.listPage(repoId, status, size, Page.offset(pg, size)), pg, size,
                items.count(repoId, status));
        m.addAttribute("pg", result);
        m.addAttribute("items", result.items());
        m.addAttribute("openQuestions", notes.findOpen().size());
        m.addAttribute("repos", repos.findAll());
        m.addAttribute("repoId", repoId);
        m.addAttribute("status", nz(status));
        m.addAttribute("page", "work");
        return "work-items";
    }

    @PostMapping("/work-items/suggest")
    public String suggest(@RequestParam long repoId, RedirectAttributes ra) {
        Repo r = repos.find(repoId);
        jobs.submit("작업 묶기: " + r.name, p -> {
            p.resultUrl("/work-items?repoId=" + repoId);
            List<Long> ids = workItems.suggest(repoId, true, p);
            return ids.isEmpty() ? "새로 묶을 커밋이 없습니다 (분석 완료된 커밋만 묶습니다)"
                    : "작업 " + ids.size() + "개를 만들었습니다. 확인 후 확정하세요";
        });
        ra.addFlashAttribute("ok", "백그라운드에서 묶기를 시작했습니다. 화면 위쪽에서 진행 상황을 볼 수 있어요");
        return "redirect:/work-items";
    }

    @PostMapping("/work-items/suggest-all")
    public String suggestAll(RedirectAttributes ra) {
        jobs.submit("모든 저장소 작업 묶기", p -> {
            p.resultUrl("/work-items");
            int total = 0;
            // 저장소마다 따로 세는 진행률을 하나로 이어 붙인다
            int[] base = {0}, cur = {0};
            JobService.Progress acc = new JobService.Progress() {
                public void total(int t) { cur[0] = t; p.total(base[0] + t); }
                public void step(String m) { p.step(m); }
                public void resultUrl(String u) { p.resultUrl(u); }
            };
            for (Repo r : repos.findActive()) {
                total += workItems.suggest(r.id, true, acc).size();
                base[0] += cur[0];
                cur[0] = 0;
            }
            return total == 0 ? "새로 묶을 커밋이 없습니다" : "작업 " + total + "개를 만들었습니다. 보강 질문에 답한 뒤 확정하세요";
        });
        ra.addFlashAttribute("ok", "백그라운드에서 모든 저장소 묶기를 시작했습니다");
        return "redirect:/work-items";
    }

    @PostMapping("/work-items/bulk")
    public String bulk(@RequestParam String action, @RequestParam(name = "ids", required = false) List<Long> ids,
                       RedirectAttributes ra) {
        if (ids == null || ids.isEmpty()) {
            ra.addFlashAttribute("error", "작업을 하나 이상 고르세요");
            return "redirect:/work-items";
        }
        if ("summarize".equals(action)) {
            List<Long> targets = new ArrayList<>(ids);
            jobs.submit("작업 " + targets.size() + "개 다시 요약", p -> {
                p.total(targets.size());
                p.resultUrl("/work-items");
                for (Long id : targets) {
                    workItems.summarize(id);
                    p.step("W" + id + " 요약");
                }
                return "작업 " + targets.size() + "개를 다시 요약했습니다";
            });
            ra.addFlashAttribute("ok", "백그라운드에서 다시 요약을 시작했습니다");
            return "redirect:/work-items";
        }
        return act(ra, "/work-items", () -> "작업 " + workItems.bulk(action, ids) + "개를 바꿨습니다");
    }

    @PostMapping("/work-items/merge")
    public String merge(@RequestParam(name = "ids", required = false) List<Long> ids, RedirectAttributes ra) {
        if (ids == null || ids.size() < 2) {
            ra.addFlashAttribute("error", "합칠 작업을 두 개 이상 고르세요");
            return "redirect:/work-items";
        }
        long target = ids.get(0);
        return act(ra, "/work-items/" + target, () -> {
            workItems.merge(target, ids.subList(1, ids.size()));
            return "작업을 합쳤습니다. 다시 요약을 눌러 내용을 갱신하세요";
        });
    }

    @GetMapping("/work-items/{id}")
    public String workItem(@PathVariable long id, Model m) {
        WorkItem w = items.find(id);
        if (w == null) return "redirect:/work-items";
        m.addAttribute("w", w);
        m.addAttribute("commits", commits.findByWorkItem(id));
        m.addAttribute("notes", notes.findByWorkItem(id));
        m.addAttribute("page", "work");
        return "work-item";
    }

    @PostMapping("/work-items/{id}")
    public String saveWorkItem(@PathVariable long id, @ModelAttribute WorkItemForm f, RedirectAttributes ra) {
        return act(ra, "/work-items/" + id, () -> {
            WorkItem w = new WorkItem();
            w.id = id;
            w.title = f.title;
            w.problem = f.problem;
            w.solution = f.solution;
            w.result = f.result;
            w.techStack = workItems.techCsvToJson(f.techStack);
            w.impact = f.impact;
            w.resumeCandidate = f.resumeCandidate;
            w.exportable = f.exportable;
            workItems.updateEditable(w);
            return "저장했습니다";
        });
    }

    @PostMapping("/work-items/{id}/summarize")
    public String summarize(@PathVariable long id, RedirectAttributes ra) {
        WorkItem w = items.find(id);
        jobs.submit("다시 요약: " + (w == null ? "W" + id : w.title), p -> {
            p.total(1);
            p.resultUrl("/work-items/" + id);
            workItems.summarize(id);
            p.step("완료");
            return "작업 요약을 다시 만들었습니다";
        });
        ra.addFlashAttribute("ok", "백그라운드에서 다시 요약하고 있어요. 끝나면 화면 위쪽에 '결과 보기'가 나타납니다");
        return "redirect:/work-items/" + id;
    }

    @PostMapping("/work-items/{id}/confirm")
    public String confirm(@PathVariable long id, @RequestParam boolean value, RedirectAttributes ra) {
        return act(ra, "/work-items/" + id, () -> {
            workItems.setConfirmed(id, value);
            return value ? "확정했습니다" : "초안으로 되돌렸습니다";
        });
    }

    @PostMapping("/work-items/{id}/delete")
    public String deleteWorkItem(@PathVariable long id, RedirectAttributes ra) {
        return act(ra, "/work-items", () -> {
            workItems.delete(id);
            return "작업을 지웠습니다 (커밋은 다시 묶을 수 있게 남습니다)";
        });
    }

    @PostMapping("/work-items/{id}/detach")
    public String detach(@PathVariable long id, @RequestParam String hash, RedirectAttributes ra) {
        return act(ra, "/work-items/" + id, () -> {
            workItems.detachCommit(id, hash);
            return "커밋을 작업에서 뺐습니다";
        });
    }

    @PostMapping("/work-items/{id}/memo")
    public String memo(@PathVariable long id, @RequestParam String memo, RedirectAttributes ra) {
        return act(ra, "/work-items/" + id, () -> {
            workItems.addMemo(id, memo);
            return "메모를 남겼습니다. '다시 요약'을 누르면 반영됩니다";
        });
    }

    @PostMapping("/notes/{noteId}/answer")
    public String answer(@PathVariable long noteId, @RequestParam long workItemId, @RequestParam String answer,
                         RedirectAttributes ra) {
        return act(ra, "/work-items/" + workItemId, () -> {
            workItems.answer(noteId, answer);
            return "답을 저장했습니다. '다시 요약'을 누르면 반영됩니다";
        });
    }

    @PostMapping("/notes/{noteId}/delete")
    public String deleteNote(@PathVariable long noteId, @RequestParam long workItemId, RedirectAttributes ra) {
        return act(ra, "/work-items/" + workItemId, () -> {
            workItems.deleteNote(noteId);
            return null;
        });
    }

    // ------------------------------------------------------------------ 문서
    @GetMapping("/documents")
    public String documents(Model m) {
        m.addAttribute("docs", docs.findAll());
        m.addAttribute("types", DocType.LABELS);
        m.addAttribute("roles", cfg.roles());
        LocalDate today = LocalDate.now();
        LocalDate halfStart = today.getMonthValue() <= 6 ? today.withDayOfYear(1) : LocalDate.of(today.getYear(), 7, 1);
        m.addAttribute("defaultFrom", halfStart);
        m.addAttribute("defaultTo", today);
        m.addAttribute("page", "docs");
        return "documents";
    }

    @PostMapping("/documents")
    public String generate(@RequestParam String type, @RequestParam String role,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                           @RequestParam(defaultValue = "false") boolean confirmedOnly,
                           @RequestParam(defaultValue = "false") boolean resumeOnly,
                           RedirectAttributes ra) {
        jobs.submit("문서 만들기: " + DocType.label(type), p -> {
            p.total(1);
            Document d = documents.generate(type, role, from, to, confirmedOnly, resumeOnly);
            p.resultUrl("/documents/" + d.id);
            p.step("완료");
            return "'" + d.title + "' 문서를 만들었습니다";
        });
        ra.addFlashAttribute("ok", "백그라운드에서 문서를 쓰고 있어요 (1분 정도). 끝나면 화면 위쪽에 '결과 보기'가 나타납니다");
        return "redirect:/documents";
    }

    @GetMapping("/documents/{id}")
    public String document(@PathVariable long id, Model m) {
        Document d = docs.find(id);
        if (d == null) return "redirect:/documents";
        m.addAttribute("d", d);
        m.addAttribute("html", md.html(d.contentMd));
        m.addAttribute("roleLabel", DocType.roleLabel(d.targetRole));
        List<WorkItem> sources = new ArrayList<>();
        for (Long wid : docs.sourceIds(id)) {
            WorkItem w = items.find(wid);
            if (w != null) sources.add(w);
        }
        m.addAttribute("sources", sources);
        m.addAttribute("page", "docs");
        return "document";
    }

    @PostMapping("/documents/{id}")
    public String saveDocument(@PathVariable long id, @RequestParam String title, @RequestParam String contentMd,
                               RedirectAttributes ra) {
        return act(ra, "/documents/" + id, () -> {
            Document d = docs.find(id);
            d.title = title;
            d.contentMd = contentMd;
            docs.update(d);
            return "저장했습니다";
        });
    }

    @PostMapping("/documents/{id}/delete")
    public String deleteDocument(@PathVariable long id, RedirectAttributes ra) {
        return act(ra, "/documents", () -> {
            docs.delete(id);
            return "문서를 지웠습니다";
        });
    }

    // ------------------------------------------------------------------ 사용량
    @GetMapping("/usage")
    public String usagePage(@RequestParam(required = false) Integer page, Model m) {
        UsageService.Report r = usage.report();
        m.addAttribute("r", r);
        int pg = Page.clamp(page), size = 15;
        m.addAttribute("pg", new Page<>(usage.recent(size, Page.offset(pg, size)), pg, size, usage.countCalls()));
        m.addAttribute("pausedUntil", usage.pausedUntil());
        m.addAttribute("manualPaused", usage.isManuallyPaused());
        m.addAttribute("pending", commits.countByStatus().stream()
                .filter(x -> "PENDING".equals(String.valueOf(x.get("status"))))
                .mapToLong(x -> ((Number) x.get("cnt")).longValue()).sum());
        m.addAttribute("taskLabels", TASK_LABELS);
        m.addAttribute("page", "usage");
        return "usage";
    }

    @PostMapping("/usage/settings")
    public String saveUsageSettings(@RequestParam int dailyAutoLimit, @RequestParam(required = false) String quietStart,
                                    @RequestParam(required = false) String quietEnd, @RequestParam int limitPauseMinutes,
                                    RedirectAttributes ra) {
        return act(ra, "/usage", () -> {
            usage.save(dailyAutoLimit, quietStart, quietEnd, limitPauseMinutes);
            return "저장했습니다";
        });
    }

    @PostMapping("/usage/pause")
    public String pauseAuto(@RequestParam boolean paused, @RequestParam(defaultValue = "/usage") String back,
                            RedirectAttributes ra) {
        String target = back.startsWith("/") && !back.startsWith("//") ? back : "/usage";
        return act(ra, target, () -> {
            usage.setManualPause(paused);
            return paused ? "자동 분석을 일시정지했습니다. 지금 분석 중인 커밋 하나는 마저 끝납니다"
                          : "자동 분석을 다시 시작합니다. 1분 안에 이어서 분석합니다";
        });
    }

    @PostMapping("/usage/resume")
    public String resumeUsage(RedirectAttributes ra) {
        return act(ra, "/usage", () -> {
            usage.resume();
            return "자동 분석을 다시 시작합니다. 아직 한도가 풀리지 않았다면 다시 멈춥니다";
        });
    }

    static final Map<String, String> TASK_LABELS = Map.of(
            "COMMIT_ANALYSIS", "커밋 분석",
            "WORK_GROUPING", "작업 묶기",
            "WORK_SUMMARY", "작업 요약",
            "DOCUMENT", "문서 생성",
            "ASSISTANT", "AI 비서",
            "SANITIZE", "내보내기 정제",
            "PING", "연결 테스트");

    // ------------------------------------------------------------------ 설정·내보내기
    @GetMapping("/settings")
    public String settings(Model m) {
        m.addAttribute("emails", settings.authorEmails());
        m.addAttribute("emailSuggestions", setup.suggestEmails());
        m.addAttribute("rules", settings.maskRules());
        m.addAttribute("exports", settings.recentExports());
        m.addAttribute("engine", llm.describe());
        m.addAttribute("claudeCommand", claudeCli.describeCommand());
        m.addAttribute("cfg", cfg);
        m.addAttribute("engines", dev.careerlog.config.RuntimeConfig.ENGINES);
        m.addAttribute("backups", backup.list());
        m.addAttribute("backupDir", backup.directory().toString());
        m.addAttribute("oldPrompt", commits.countOldPrompt(Prompts.COMMIT_ANALYSIS.label()));
        m.addAttribute("prompts", Prompts.ALL);
        m.addAttribute("page", "settings");
        return "settings";
    }

    @PostMapping("/settings/emails")
    public String addEmail(@RequestParam String email, @RequestParam(defaultValue = "/settings") String back,
                           RedirectAttributes ra) {
        String target = back.startsWith("/") && !back.startsWith("//") ? back : "/settings";
        return act(ra, target, () -> {
            if (email == null || !email.contains("@")) throw new IllegalArgumentException("이메일 형식이 아닙니다");
            settings.addAuthorEmail(email.trim());
            for (Repo x : repos.findActive()) scanService.scanAndAnalyzeAsync(x.id);
            return "추가했습니다. 이 이메일로 작성된 커밋을 백그라운드에서 다시 모읍니다";
        });
    }

    @PostMapping("/settings/emails/delete")
    public String removeEmail(@RequestParam String email, RedirectAttributes ra) {
        return act(ra, "/settings", () -> {
            settings.removeAuthorEmail(email);
            return "지웠습니다";
        });
    }

    @PostMapping("/settings/masks")
    public String addMask(@RequestParam String pattern, @RequestParam String replacement,
                          @RequestParam(defaultValue = "false") boolean isRegex, RedirectAttributes ra) {
        return act(ra, "/settings", () -> {
            MaskRule r = new MaskRule();
            r.pattern = pattern;
            r.replacement = replacement;
            r.isRegex = isRegex;
            settings.addMaskRule(r);
            return "정제 규칙을 추가했습니다";
        });
    }

    @PostMapping("/settings/masks/{id}/delete")
    public String removeMask(@PathVariable long id, RedirectAttributes ra) {
        return act(ra, "/settings", () -> {
            settings.removeMaskRule(id);
            return "지웠습니다";
        });
    }

    @PostMapping("/settings/llm-test")
    public String llmTest(RedirectAttributes ra) {
        return act(ra, "/settings", () -> {
            LlmRouter.Result r = llm.complete(LlmTask.PING, "OK 라고만 답하세요.", "연결 테스트");
            return "LLM 응답: " + (r.text().length() > 100 ? r.text().substring(0, 100) : r.text()) + " (" + r.model() + ")";
        });
    }

    @PostMapping("/settings/runtime")
    public String saveRuntime(@RequestParam Map<String, String> form, RedirectAttributes ra) {
        return act(ra, "/settings", () -> {
            Map<String, String> v = new LinkedHashMap<>();
            for (String k : List.of("commit-engine", "writer-engine", "claude-path", "claude-model", "claude-commit-model",
                    "anthropic-model", "anthropic-commit-model", "ollama-base-url", "ollama-model", "batch-size",
                    "export-path", "export-time", "roles")) {
                if (form.containsKey(k)) v.put(k, form.get(k));
            }
            // 체크박스는 체크하지 않으면 값이 오지 않는다
            v.put("export-enabled", String.valueOf(form.containsKey("export-enabled")));
            v.put("export-push", String.valueOf(form.containsKey("export-push")));
            v.put("export-llm-rewrite", String.valueOf(form.containsKey("export-llm-rewrite")));
            for (String e : List.of("commit-engine", "writer-engine")) {
                if (v.get(e) != null && !dev.careerlog.config.RuntimeConfig.ENGINES.contains(v.get(e))) {
                    throw new IllegalArgumentException("알 수 없는 엔진: " + v.get(e));
                }
            }
            dev.careerlog.config.RuntimeConfig.validateClaudePath(v.get("claude-path"));
            String t = v.getOrDefault("export-time", "");
            if (!t.isBlank() && !t.matches("\\d{2}:\\d{2}")) throw new IllegalArgumentException("내보내기 시각은 23:00 처럼 적어 주세요");
            String bs = v.getOrDefault("batch-size", "");
            if (!bs.isBlank() && !bs.matches("\\d{1,2}")) throw new IllegalArgumentException("한 번에 분석할 커밋 수는 1~50 사이 숫자로 적어 주세요");
            String path = v.getOrDefault("export-path", "");
            if (!path.isBlank()) {
                String norm = dev.careerlog.git.PathNormalizer.normalize(path);
                for (Repo r : repos.findAll()) {
                    if (norm.equals(dev.careerlog.git.PathNormalizer.normalize(r.localPath))) {
                        throw new IllegalArgumentException("내보내기 폴더가 분석 대상 저장소(" + r.name + ")와 같습니다. 다른 폴더를 고르세요");
                    }
                }
            }
            cfg.save(v);
            return "설정을 저장했습니다. 다시 켜지 않아도 바로 적용됩니다";
        });
    }

    @PostMapping("/backups")
    public String createBackup(RedirectAttributes ra) {
        return act(ra, "/settings", () -> "백업을 만들었습니다: " + backup.create().name());
    }

    @GetMapping("/backups/{name}")
    public org.springframework.http.ResponseEntity<org.springframework.core.io.Resource> downloadBackup(@PathVariable String name) {
        return backup.resolve(name)
                .map(p -> org.springframework.http.ResponseEntity.ok()
                        .header("Content-Disposition", "attachment; filename=\"" + name + "\"")
                        .body((org.springframework.core.io.Resource) new org.springframework.core.io.FileSystemResource(p)))
                .orElse(org.springframework.http.ResponseEntity.notFound().build());
    }

    @PostMapping("/analysis/reanalyze-old")
    public String reanalyzeOld(RedirectAttributes ra) {
        return act(ra, "/settings", () -> "예전 프롬프트로 분석된 커밋 " + commits.resetOldPrompt(Prompts.COMMIT_ANALYSIS.label())
                + "개를 다시 분석 대기로 돌렸습니다. 하루 자동 분석 한도 안에서 차례로 다시 분석합니다");
    }

    @PostMapping("/export/run")
    public String runExport(RedirectAttributes ra) {
        jobs.submit("career-log 내보내기", p -> {
            p.total(1);
            p.resultUrl("/settings");
            ExportLog l = export.export();
            p.step("완료");
            if ("FAILED".equals(l.status)) throw new IllegalStateException("내보내기 실패: " + l.message);
            return l.message;
        });
        ra.addFlashAttribute("ok", "백그라운드에서 내보내기를 시작했습니다");
        return "redirect:/settings";
    }

    // ------------------------------------------------------------------ 보강 질문 모아 답하기
    @GetMapping("/questions")
    public String questions(Model m) {
        List<WorkItemNote> open = notes.findOpen();
        Map<Long, List<WorkItemNote>> byItem = new LinkedHashMap<>();
        for (WorkItemNote n : open) byItem.computeIfAbsent(n.workItemId, k -> new ArrayList<>()).add(n);
        m.addAttribute("byItem", byItem);
        m.addAttribute("count", open.size());
        m.addAttribute("page", "questions");
        return "questions";
    }

    @PostMapping("/questions")
    public String answerAll(@RequestParam Map<String, String> form,
                            @RequestParam(defaultValue = "false") boolean resummarize, RedirectAttributes ra) {
        Set<Long> touched = new LinkedHashSet<>();
        int answered = 0;
        for (Map.Entry<String, String> e : form.entrySet()) {
            if (!e.getKey().startsWith("answer_") || e.getValue() == null || e.getValue().isBlank()) continue;
            String[] parts = e.getKey().split("_"); // answer_{noteId}_{workItemId}
            workItems.answer(Long.parseLong(parts[1]), e.getValue());
            touched.add(Long.parseLong(parts[2]));
            answered++;
        }
        if (answered == 0) {
            ra.addFlashAttribute("error", "답을 하나도 적지 않았습니다");
            return "redirect:/questions";
        }
        String msg = "답 " + answered + "개를 저장했습니다";
        if (resummarize) {
            List<Long> targets = new ArrayList<>(touched);
            jobs.submit("답을 반영해 작업 " + targets.size() + "개 다시 요약", p -> {
                p.total(targets.size());
                p.resultUrl("/work-items");
                for (Long id : targets) {
                    workItems.summarize(id);
                    p.step("W" + id + " 요약");
                }
                return "작업 " + targets.size() + "개에 답을 반영했습니다";
            });
            msg += ". 답한 작업 " + targets.size() + "개를 백그라운드에서 다시 요약합니다";
        }
        ra.addFlashAttribute("ok", msg);
        return "redirect:/questions";
    }

    @GetMapping("/export/preview")
    public String preview(Model m) {
        Map<String, String> files = export.preview();
        Map<String, String> html = new LinkedHashMap<>();
        files.forEach((k, v) -> html.put(k, md.html(v)));
        m.addAttribute("files", html);
        m.addAttribute("page", "settings");
        return "export-preview";
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    // ------------------------------------------------------------------ 폼
    public static class RepoForm {
        public String name;
        public String localPath;
        public String projectName;
        public String clientName;
        public String exportName;
        public String myRole;
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        public LocalDate periodStart;
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        public LocalDate periodEnd;
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        public LocalDate backfillFrom;
        public boolean installHook;

        public void setName(String v) { name = v; }
        public void setLocalPath(String v) { localPath = v; }
        public void setProjectName(String v) { projectName = v; }
        public void setClientName(String v) { clientName = v; }
        public void setExportName(String v) { exportName = v; }
        public void setMyRole(String v) { myRole = v; }
        public void setPeriodStart(LocalDate v) { periodStart = v; }
        public void setPeriodEnd(LocalDate v) { periodEnd = v; }
        public void setBackfillFrom(LocalDate v) { backfillFrom = v; }
        public void setInstallHook(boolean v) { installHook = v; }

        Repo toRepo() {
            Repo r = new Repo();
            r.name = blank(name);
            r.localPath = localPath;
            r.projectName = blank(projectName);
            r.clientName = blank(clientName);
            r.exportName = blank(exportName);
            r.myRole = blank(myRole);
            r.periodStart = periodStart;
            r.periodEnd = periodEnd;
            r.backfillFrom = backfillFrom;
            return r;
        }
    }

    public static class WorkItemForm {
        public String title;
        public String problem;
        public String solution;
        public String result;
        public String techStack;
        public String impact;
        public boolean resumeCandidate;
        public boolean exportable;

        public void setTitle(String v) { title = v; }
        public void setProblem(String v) { problem = v; }
        public void setSolution(String v) { solution = v; }
        public void setResult(String v) { result = v; }
        public void setTechStack(String v) { techStack = v; }
        public void setImpact(String v) { impact = v; }
        public void setResumeCandidate(boolean v) { resumeCandidate = v; }
        public void setExportable(boolean v) { exportable = v; }
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
