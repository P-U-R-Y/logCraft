package dev.logcraft.web;

import dev.logcraft.domain.*;
import dev.logcraft.mapper.*;
import dev.logcraft.service.*;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** JSON API (설계 문서의 API 목록). 화면 없이 스크립트에서 쓸 때 사용한다. */
@RestController
@RequestMapping("/api")
public class ApiController {

    private final RepoMapper repos;
    private final CommitMapper commits;
    private final NoteMapper notes;
    private final DocumentMapper docs;
    private final ScanService scan;
    private final RepoService repoService;
    private final WorkItemService workItems;
    private final DocumentService documents;
    private final AssistantService assistant;
    private final Markdown md;
    private final JobService jobService;
    private final WorkItemMapper items;
    private final UsageService usage;
    private final AnalysisService analysis;

    public ApiController(WorkItemMapper items, UsageService usage, AnalysisService analysis, JobService jobService, RepoMapper repos, CommitMapper commits, NoteMapper notes, DocumentMapper docs,
                         ScanService scan, RepoService repoService, WorkItemService workItems,
                         DocumentService documents, AssistantService assistant, Markdown md) {
        this.repos = repos;
        this.commits = commits;
        this.notes = notes;
        this.docs = docs;
        this.scan = scan;
        this.repoService = repoService;
        this.workItems = workItems;
        this.documents = documents;
        this.assistant = assistant;
        this.md = md;
        this.jobService = jobService;
        this.items = items;
        this.usage = usage;
        this.analysis = analysis;
    }

    /**
     * 화면의 '지금 상태'·'오늘 자동 분석' 숫자를 새로고침 없이 맞추기 위한 요약.
     * 자동 분석은 스케줄러·커밋 훅이 화면과 상관없이 돌리므로, 화면이 이 값을 주기적으로 묻는다.
     */
    @GetMapping("/status")
    public Map<String, Object> status() {
        Map<String, Long> counts = new java.util.HashMap<>();
        for (Map<String, Object> row : commits.countByStatus()) {
            counts.put(String.valueOf(row.get("status")), ((Number) row.get("cnt")).longValue());
        }
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("done", counts.getOrDefault("DONE", 0L));
        m.put("pending", counts.getOrDefault("PENDING", 0L));
        m.put("failed", counts.getOrDefault("FAILED", 0L));
        m.put("items", items.count(null, null));
        m.put("openQuestions", notes.findOpen().size());
        m.put("autoToday", usage.automaticCallsToday());
        m.put("autoLimit", usage.settings().dailyAutoLimit());
        String blocked = usage.automaticBlockedReason();
        m.put("autoBlocked", blocked == null ? "" : blocked);
        m.put("paused", usage.isManuallyPaused());
        m.put("analyzing", analysis.isRunning());
        java.time.OffsetDateTime last = commits.lastAnalyzedAt();
        m.put("lastAnalyzedAt", last == null ? "" : last.atZoneSameInstant(java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm")));
        return m;
    }

    /** post-commit 훅 알림. 서버는 등록된 저장소만 처리한다. */
    @PostMapping("/hooks/commit")
    public ResponseEntity<Map<String, String>> hook(@RequestParam String path) {
        return ResponseEntity.accepted().body(Map.of("result", scan.onHook(path)));
    }

    @GetMapping("/repos")
    public List<Repo> repos() {
        return repos.findAll();
    }

    @PostMapping("/repos")
    public Repo register(@RequestBody Repo r) throws Exception {
        return repoService.register(r);
    }

    @PostMapping("/repos/{id}/scan")
    public ScanService.ScanSummary scan(@PathVariable long id) {
        return scan.scan(id);
    }

    @GetMapping("/commits")
    public List<CommitLog> commits(@RequestParam(required = false) Long repo,
                                   @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                   @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                   @RequestParam(required = false) String category) {
        return commits.search(repo, from, to, category, null, null, null, 500, 0);
    }

    @PostMapping("/work-items/suggest")
    public Map<String, Object> suggest(@RequestParam long repoId) {
        return Map.of("created", workItems.suggest(repoId, true));
    }

    @PutMapping("/work-items/{id}")
    public Map<String, Object> updateWorkItem(@PathVariable long id, @RequestBody WorkItem w) {
        w.id = id;
        workItems.updateEditable(w);
        if (w.status != null) workItems.setConfirmed(id, "CONFIRMED".equals(w.status));
        return Map.of("ok", true);
    }

    @GetMapping("/work-items/{id}/questions")
    public List<WorkItemNote> questions(@PathVariable long id) {
        return notes.findByWorkItem(id);
    }

    @PostMapping("/work-items/{id}/questions")
    public Map<String, Object> answer(@PathVariable long id, @RequestBody Map<String, String> body) {
        workItems.answer(Long.parseLong(body.get("noteId")), body.get("answer"));
        return Map.of("ok", true);
    }

    @PostMapping("/documents")
    public Document generate(@RequestBody Map<String, String> body) {
        LocalDate from = body.get("from") == null ? null : LocalDate.parse(body.get("from"));
        LocalDate to = body.get("to") == null ? null : LocalDate.parse(body.get("to"));
        return documents.generate(body.getOrDefault("type", DocType.REPORT), body.getOrDefault("focus", ""),
                from, to, Boolean.parseBoolean(body.getOrDefault("confirmedOnly", "false")),
                Boolean.parseBoolean(body.getOrDefault("highlightOnly", "false")), body.getOrDefault("lang", "ko"));
    }

    @GetMapping("/documents/{id}")
    public Map<String, Object> document(@PathVariable long id) {
        return Map.of("document", dev.logcraft.support.NotFoundException.require(docs.find(id), "문서"), "sources", docs.sourceIds(id));
    }

    /** AI 비서 (화면의 채팅창이 쓴다) */
    @PostMapping("/assistant/ask")
    public Map<String, String> ask(@RequestBody Map<String, String> body) {
        String from = body.get("from"), to = body.get("to");
        String answer = assistant.ask(body.get("question"),
                from == null || from.isBlank() ? null : LocalDate.parse(from),
                to == null || to.isBlank() ? null : LocalDate.parse(to));
        return Map.of("answer", answer, "html", md.html(answer));
    }

    /** 화면 위쪽 진행 표시줄이 2초마다 묻는다 */
    @GetMapping("/jobs")
    public List<Map<String, Object>> jobs() {
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (JobService.Job j : jobService.visible()) {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("id", j.id);
            m.put("label", j.label);
            m.put("status", j.status);
            m.put("done", j.done);
            m.put("total", j.total);
            m.put("percent", j.percent());
            m.put("message", j.message);
            m.put("resultUrl", j.resultUrl);
            out.add(m);
        }
        return out;
    }

    @ExceptionHandler(dev.logcraft.support.NotFoundException.class)
    public ResponseEntity<Map<String, String>> notFound(Exception e) {
        return ResponseEntity.status(404).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, String>> error(Exception e) {
        int status = dev.logcraft.support.UserMessages.isExpected(e)
                || e instanceof org.springframework.web.bind.MissingServletRequestParameterException
                || e instanceof org.springframework.http.converter.HttpMessageNotReadableException
                || e instanceof java.time.format.DateTimeParseException ? 400 : 500;
        String msg = status == 400 && !dev.logcraft.support.UserMessages.isExpected(e)
                ? "요청 형식이 올바르지 않습니다" : dev.logcraft.support.UserMessages.of(e);
        return ResponseEntity.status(status).body(Map.of("error", msg));
    }
}
