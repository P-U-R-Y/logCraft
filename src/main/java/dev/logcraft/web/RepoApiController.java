package dev.logcraft.web;

import dev.logcraft.domain.CommitLog;
import dev.logcraft.domain.Repo;
import dev.logcraft.service.AnalysisService;
import dev.logcraft.service.RepoService;
import dev.logcraft.service.ScanService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** JSON API: 저장소 등록·스캔, 커밋 훅, 커밋 조회 (화면 없이 스크립트에서 쓸 때) */
@RestController
@RequestMapping("/api")
public class RepoApiController extends ApiSupport {

    private final RepoService repos;
    private final ScanService scan;
    private final AnalysisService analysis;

    public RepoApiController(RepoService repos, ScanService scan, AnalysisService analysis) {
        this.repos = repos;
        this.scan = scan;
        this.analysis = analysis;
    }

    /** post-commit 훅 알림. 서버는 등록된 저장소만 처리한다. */
    @PostMapping("/hooks/commit")
    public ResponseEntity<Map<String, String>> hook(@RequestParam String path) {
        return ResponseEntity.accepted().body(Map.of("result", scan.onHook(path)));
    }

    @GetMapping("/repos")
    public List<Repo> repos() {
        return repos.list();
    }

    @PostMapping("/repos")
    public Repo register(@RequestBody Repo r) throws Exception {
        return repos.register(r);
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
        return analysis.search(repo, from, to, category, null, null, null, 500, 0).commits();
    }
}
