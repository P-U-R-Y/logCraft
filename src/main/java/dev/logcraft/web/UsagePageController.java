package dev.logcraft.web;

import dev.logcraft.config.AppProperties;
import dev.logcraft.domain.*;
import dev.logcraft.llm.ClaudeCliEngine;
import dev.logcraft.llm.LlmRouter;
import dev.logcraft.llm.LlmTask;
import dev.logcraft.mapper.*;
import dev.logcraft.service.*;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.util.*;

/** LLM 사용량과 자동 분석 한도 */
@Controller
public class UsagePageController {

    private final CommitMapper commits;
    private final UsageService usage;

    public UsagePageController(CommitMapper commits, UsageService usage) {
        this.commits = commits;
        this.usage = usage;
    }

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
        return Flash.act(ra, "/usage", () -> {
            usage.save(dailyAutoLimit, quietStart, quietEnd, limitPauseMinutes);
            return "저장했습니다";
        });
    }

    @PostMapping("/usage/pause")
    public String pauseAuto(@RequestParam boolean paused, @RequestParam(defaultValue = "/usage") String back,
                            RedirectAttributes ra) {
        String target = Flash.localPath(back, "/usage");
        return Flash.act(ra, target, () -> {
            usage.setManualPause(paused);
            return paused ? "자동 분석을 일시정지했습니다. 지금 분석 중인 커밋 하나는 마저 끝납니다"
                          : "자동 분석을 다시 시작합니다. 1분 안에 이어서 분석합니다";
        });
    }

    @PostMapping("/usage/resume")
    public String resumeUsage(RedirectAttributes ra) {
        return Flash.act(ra, "/usage", () -> {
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
            "SUGGEST", "설정 도우미",
            "PING", "연결 테스트");
}
