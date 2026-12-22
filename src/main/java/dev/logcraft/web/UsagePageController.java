package dev.logcraft.web;

import dev.logcraft.domain.*;
import dev.logcraft.llm.LlmTask;
import dev.logcraft.service.*;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

/** LLM 사용량과 자동 분석 한도 */
@Controller
public class UsagePageController {

    private final UsageService usage;
    private final StatusService status;
    private final ActivityService activity;
    private final EffectService effect;
    private final RepoService repos;

    public UsagePageController(UsageService usage, StatusService status, ActivityService activity, EffectService effect, RepoService repos) {
        this.effect = effect;
        this.repos = repos;
        this.usage = usage;
        this.status = status;
        this.activity = activity;
    }

    @GetMapping("/usage")
    public String usagePage(@RequestParam(required = false) Integer page, @RequestParam(name = "repo", required = false) List<Long> repo, Model m) {
        List<Long> chosen = repo == null ? List.of() : repo;
        m.addAttribute("effect", effect.report(chosen));
        m.addAttribute("effectRepos", chosen);
        m.addAttribute("effectQuery", chosen.stream().map(r -> "repo=" + r).collect(Collectors.joining("&")));
        m.addAttribute("repos", repos.list());
        m.addAttribute("trialFrom", LocalDate.now().minusDays(6));   // 손으로 한 번에 정리할 만한 한 주
        m.addAttribute("trialTo", LocalDate.now());
        UsageService.Report r = usage.report();
        m.addAttribute("r", r);
        m.addAttribute("act", activity.summary());
        int pg = Page.clamp(page), size = 15;
        m.addAttribute("pg", new Page<>(usage.recent(size, Page.offset(pg, size)), pg, size, usage.countCalls()));
        m.addAttribute("pausedUntil", usage.pausedUntil());
        m.addAttribute("manualPaused", usage.isManuallyPaused());
        m.addAttribute("auto", status.autoState(status.snapshot()));
        m.addAttribute("pending", status.commitCounts().getOrDefault(Status.Commit.PENDING, 0L));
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

    // ------------------------------------------------------------ 시간 재기 (손으로 → logCraft 로)
    @PostMapping("/usage/trials")
    public String startTrial(@RequestParam(required = false) Long repoId,
                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, RedirectAttributes ra) {
        return Flash.act(ra, "/usage#effect", () -> {
            return effect.toolFirst(effect.startTrial(repoId, from, to))
                    ? "이번에는 logCraft 로 먼저 합니다. 작업을 확인·확정해 정리를 마친 뒤 '끝'을 누르세요"
                    : "이번에는 손으로 먼저 합니다. logCraft 를 보지 말고 커밋 기록만으로 정리한 뒤 '끝'을 누르세요";
        });
    }

    @PostMapping("/usage/trials/{id}/next")
    public String nextTrialStep(@PathVariable long id, RedirectAttributes ra) {
        return Flash.act(ra, "/usage#effect", () -> effect.nextStep(id));
    }

    @PostMapping("/usage/trials/{id}/delete")
    public String deleteTrial(@PathVariable long id, RedirectAttributes ra) {
        return Flash.act(ra, "/usage#effect", () -> {
            effect.deleteTrial(id);
            return "지웠습니다";
        });
    }

    @PostMapping("/usage/pause")
    public String pauseAuto(@RequestParam boolean paused, @RequestParam(defaultValue = "/usage") String back,
                            RedirectAttributes ra) {
        String target = Flash.localPath(back, "/usage");
        return Flash.act(ra, target, () -> {
            usage.setManualPause(paused);
            return paused ? "오늘은 자동 분석을 쉽니다. 내일 0시에 알아서 다시 시작합니다"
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

    static final Map<String, String> TASK_LABELS = Arrays.stream(LlmTask.values())
            .collect(Collectors.toUnmodifiableMap(LlmTask::name, LlmTask::label));
}
