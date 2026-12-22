package dev.logcraft.service;

import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.domain.CommitLog;
import dev.logcraft.domain.Repo;
import dev.logcraft.mapper.RepoMapper;
import dev.logcraft.support.FailureLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 분석이 끝난 커밋을 알아서 작업으로 묶고 요약한다. 만들어지는 것은 모두 초안이고, 확정하거나 직접 고친 작업은 건드리지 않는다.
 * 일하는 도중에 반쪽짜리 작업을 만들지 않게, 마지막 커밋 뒤 두 시간이 지났거나 커밋이 많이 쌓였을 때 묶는다.
 */
@Service
public class AutoGrouping {

    private static final Logger log = LoggerFactory.getLogger(AutoGrouping.class);
    static final Duration QUIET = Duration.ofHours(2);
    static final int MANY = 20;
    private static final int MAX_SUMMARY_TRIES = 2;

    private final RepoMapper repos;
    private final WorkItemService work;
    private final StatusService status;
    private final UsageService usage;
    private final AnalysisService analysis;
    private final JobService jobs;
    private final RuntimeConfig cfg;
    private final Map<Long, Integer> summaryTries = new ConcurrentHashMap<>();
    private volatile Instant nextTry = Instant.EPOCH;

    public AutoGrouping(RepoMapper repos, WorkItemService work, StatusService status, UsageService usage,
                        AnalysisService analysis, JobService jobs, RuntimeConfig cfg) {
        this.repos = repos;
        this.work = work;
        this.status = status;
        this.usage = usage;
        this.analysis = analysis;
        this.jobs = jobs;
        this.cfg = cfg;
    }

    @Scheduled(initialDelayString = "${app.grouping.initial-delay-ms:180000}", fixedDelayString = "${app.grouping.interval-ms:300000}")
    public void run() {
        if (!cfg.autoGroup() || jobs.anyActive() || Instant.now().isBefore(nextTry) || blocked()) return;
        // 분석이 남아 있으면 끝난 뒤에: 같은 일의 커밋이 반만 묶이지 않게
        if (status.commitCounts().getOrDefault("PENDING", 0L) > 0) return;
        List<Repo> ready = new ArrayList<>();
        for (Repo r : repos.findActive()) if (ready(work.ungrouped(r.id), OffsetDateTime.now())) ready.add(r);
        List<Long> unfinished = work.unsummarized().stream().filter(id -> summaryTries.getOrDefault(id, 0) < MAX_SUMMARY_TRIES).toList();
        if (ready.isEmpty() && unfinished.isEmpty()) return;
        jobs.submit("작업 자동 묶기", p -> group(ready, unfinished, p));
    }

    private String group(List<Repo> ready, List<Long> unfinished, JobService.Progress p) {
        p.resultUrl("/work-items?status=DRAFT");
        int n = 0;
        try {
            for (Repo r : ready) {
                if (blocked()) break;
                n += work.suggestAutomatically(r.id, p, this::blocked).size();
            }
        } catch (RuntimeException e) {
            nextTry = Instant.now().plus(Duration.ofHours(1));   // 같은 실패를 5분마다 되풀이하지 않게
            throw e;
        }
        for (Long id : unfinished) {
            if (blocked()) break;
            summaryTries.merge(id, 1, Integer::sum);
            try {
                work.summarize(id, true);
                n++;
            } catch (RuntimeException e) {
                FailureLog.warn(log, "작업 W" + id + " 요약 실패", e);
            }
        }
        return n == 0 ? "정리할 것이 없습니다" : "작업 " + n + "개를 초안으로 정리했습니다. 확인하고 확정하세요";
    }

    static boolean ready(List<CommitLog> ungrouped, OffsetDateTime now) {
        if (ungrouped.isEmpty()) return false;
        OffsetDateTime last = ungrouped.get(ungrouped.size() - 1).committedAt;
        return ungrouped.size() >= MANY || last.isBefore(now.minus(QUIET));
    }

    private boolean blocked() {
        return usage.automaticBlockedReason() != null || analysis.lastEngineError() != null || analysis.waitingForNetworkUntil() != null;
    }
}
