package dev.logcraft.web;

import dev.logcraft.config.AlreadyRunning;
import dev.logcraft.domain.Status;
import dev.logcraft.service.BrowserOpener;
import dev.logcraft.service.EffectService;
import dev.logcraft.service.JobService;
import dev.logcraft.service.StatusService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 화면이 주기적으로 묻는 값: '지금 상태' 숫자와 백그라운드 작업 진행 */
@RestController
@RequestMapping("/api")
public class StatusApiController extends ApiSupport {

    private final StatusService status;
    private final JobService jobs;
    private final BrowserOpener browser;
    private final EffectService effect;

    public StatusApiController(StatusService status, JobService jobs, BrowserOpener browser, EffectService effect) {
        this.effect = effect;
        this.browser = browser;
        this.status = status;
        this.jobs = jobs;
    }

    /**
     * 화면의 '지금 상태'·'오늘 자동 분석' 숫자를 새로고침 없이 맞추기 위한 요약.
     * 자동 분석은 스케줄러·커밋 훅이 화면과 상관없이 돌리므로, 화면이 이 값을 주기적으로 묻는다.
     */
    @GetMapping("/status")
    public Map<String, Object> status() {
        StatusService.Snapshot s = status.snapshot();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("done", s.count(Status.Commit.DONE));
        m.put("pending", s.count(Status.Commit.PENDING));
        m.put("failed", s.count(Status.Commit.FAILED));
        m.put("items", s.items());
        m.put("openQuestions", s.openQuestions());
        m.put("autoToday", s.autoToday());
        m.put("autoLimit", s.autoLimit());
        m.put("autoBlocked", s.autoBlocked() == null ? "" : s.autoBlocked());
        StatusService.AutoState a = status.autoState(s);
        m.put("autoLevel", a.level());
        m.put("autoLabel", a.label());
        m.put("autoDetail", a.detail());
        m.put("paused", s.paused());
        m.put("analyzing", s.analyzing());
        m.put("lastAnalyzedAt", s.lastAnalyzedAt());
        return m;
    }

    /** 효과 지표: 계산에 쓴 숫자와 정의 (표·그래프를 직접 만들 때) */
    @GetMapping("/effect")
    public Map<String, Object> effect(@RequestParam(name = "repo", required = false) List<Long> repos) {
        return effect.data(repos);
    }

    /** 켜져 있는데 또 실행했을 때, 새로 뜬 쪽이 부른다: 이 프로그램이 화면을 열어 준다 */
    @PostMapping("/open")
    public Map<String, Object> open() {
        String url = browser.oneTimeUrl();
        return Map.of("version", AlreadyRunning.version(), "opened", browser.open(url), "url", url);
    }

    /** 화면 위쪽 진행 표시줄이 묻는다 */
    @GetMapping("/jobs")
    public List<Map<String, Object>> jobs() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (JobService.Job j : jobs.visible()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", j.id);
            m.put("label", j.label);
            m.put("status", j.status);
            m.put("done", j.done);
            m.put("total", j.total);
            m.put("percent", j.percent());
            m.put("minutes", j.minutes());
            m.put("message", j.message);
            m.put("resultUrl", j.resultUrl);
            out.add(m);
        }
        return out;
    }
}
