package dev.logcraft.web;

import dev.logcraft.domain.CommitLog;
import dev.logcraft.service.AnalysisService;
import dev.logcraft.service.JobService;
import dev.logcraft.service.RepoService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.util.Map;

/** 타임라인(커밋 분석 결과)과 분석 실행·재시도 */
@Controller
public class TimelinePageController {

    private final AnalysisService analysis;
    private final RepoService repos;
    private final JobService jobs;

    public TimelinePageController(AnalysisService analysis, RepoService repos, JobService jobs) {
        this.analysis = analysis;
        this.repos = repos;
        this.jobs = jobs;
    }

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
        Page<CommitLog> result = Page.load(page, 30, analysis.countSearch(repoId, from, to, category, resumeValue, status, q),
                (limit, offset) -> analysis.search(repoId, from, to, category, resumeValue, status, q, limit, offset));
        m.addAttribute("failed", analysis.countSearch(null, null, null, null, null, "FAILED", null));
        m.addAttribute("pg", result);
        m.addAttribute("commits", result.items());
        m.addAttribute("repos", repos.list());
        m.addAttribute("f", Map.of("repoId", repoId == null ? "" : repoId, "from", from == null ? "" : from,
                "to", to == null ? "" : to, "category", Flash.nz(category), "resumeValue", Flash.nz(resumeValue),
                "status", Flash.nz(status), "q", Flash.nz(q)));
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
        ra.addFlashAttribute("ok", "백그라운드에서 대기 커밋을 분석합니다. 진행 상황은 화면 위쪽에 보입니다");
        return "redirect:" + Flash.keepView("/timeline");
    }

    @PostMapping("/analysis/retry-failed")
    public String retryFailed(RedirectAttributes ra) {
        return Flash.act(ra, "/timeline", () -> "실패한 커밋 " + analysis.retryAllFailed() + "개를 다시 분석 대기로 돌렸습니다");
    }

    @PostMapping("/commits/{hash}/reanalyze")
    public String reanalyze(@PathVariable String hash, RedirectAttributes ra) {
        return Flash.act(ra, "/timeline", () -> analysis.analyzeNow(hash) ? "다시 분석했습니다" : "분석에 실패했습니다. 오류 내용을 확인하세요");
    }

    /** 예전 프롬프트로 분석한 커밋을 다시 분석 대기로 (설정 화면의 프롬프트 칸에서) */
    @PostMapping("/analysis/reanalyze-old")
    public String reanalyzeOld(RedirectAttributes ra) {
        return Flash.act(ra, "/settings", () -> "예전 프롬프트로 분석된 커밋 " + analysis.resetOldPromptAnalyses()
                + "개를 다시 분석 대기로 돌렸습니다. 하루 자동 분석 한도 안에서 차례로 다시 분석합니다");
    }
}
