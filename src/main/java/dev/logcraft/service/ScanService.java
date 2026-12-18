package dev.logcraft.service;

import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.mapper.WorkItemMapper;
import dev.logcraft.domain.Status;
import dev.logcraft.config.AppProperties;
import dev.logcraft.domain.CommitLog;
import dev.logcraft.domain.Repo;
import dev.logcraft.git.GitScanner;
import dev.logcraft.git.PathNormalizer;
import dev.logcraft.mapper.CommitMapper;
import dev.logcraft.mapper.RepoMapper;
import dev.logcraft.mapper.SettingsMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/** 저장소를 훑어 본인 커밋을 PENDING으로 등록한다. 훅 알림과 주기 스캔이 모두 여기로 온다. */
@Service
public class ScanService {

    private final RuntimeConfig cfg;

    private static final Logger log = LoggerFactory.getLogger(ScanService.class);
    private final RepoMapper repos;
    private final CommitMapper commits;
    private final SettingsMapper settings;
    private final WorkItemMapper workItems;
    private final GitScanner scanner;
    private final AnalysisService analysis;
    private final AppProperties app;
    private final ScanService self;
    private final Map<Long, ReentrantLock> locks = new ConcurrentHashMap<>();

    public ScanService(WorkItemMapper workItems, RepoMapper repos, CommitMapper commits, SettingsMapper settings, GitScanner scanner,
                       AnalysisService analysis, AppProperties app, @Lazy ScanService self, RuntimeConfig cfg) {
        this.cfg = cfg;
        this.repos = repos;
        this.commits = commits;
        this.settings = settings;
        this.workItems = workItems;
        this.scanner = scanner;
        this.analysis = analysis;
        this.app = app;
        this.self = self;
    }

    public record ScanSummary(String repo, int added, int skipped, int superseded, String message) {}

    public ScanSummary scan(long repoId) {
        Repo repo = repos.find(repoId);
        if (repo == null) throw new IllegalArgumentException("저장소 없음: " + repoId);
        ReentrantLock lock = locks.computeIfAbsent(repoId, k -> new ReentrantLock());
        if (!lock.tryLock()) return new ScanSummary(repo.name, 0, 0, 0, "이미 스캔 중입니다");
        try {
            Set<String> emails = new HashSet<>(settings.authorEmails());
            if (emails.isEmpty()) {
                return new ScanSummary(repo.name, 0, 0, 0, "설정에서 본인 커밋 이메일을 먼저 등록하세요");
            }
            Map<String, OffsetDateTime> known = new HashMap<>();
            for (CommitLog c : commits.liveCommits(repoId)) known.put(c.hash, c.committedAt);

            GitScanner.ScanResult r = scanner.scan(repoId, repo.localPath, emails, repo.backfillFrom, known);
            int added = 0, skipped = 0;
            for (CommitLog c : r.newCommits()) {
                added += commits.insertIgnore(c);
                if (Status.Commit.SKIPPED.equals(c.summaryStatus)) skipped++;
            }
            if (!r.superseded().isEmpty()) {
                List<Long> touched = commits.workItemsOf(r.superseded());
                commits.markSuperseded(r.superseded());
                // amend·rebase 로 커밋이 모두 빠진 작업은 빈 껍데기로 남지 않게 지운다
                for (Long w : touched) {
                    if (commits.countByWorkItem(w) == 0) workItems.delete(w);
                    else workItems.recomputePeriod(w);
                }
            }
            repos.markScanned(repoId, r.head());
            String msg = "새 커밋 " + added + "개 (분석 제외 " + skipped + "개), 대체됨 " + r.superseded().size() + "개";
            log.info("scan {}: {}", repo.name, msg);
            return new ScanSummary(repo.name, added, skipped, r.superseded().size(), msg);
        } catch (Exception e) {
            log.warn("scan failed {}: {}", repo.name, e.toString());
            return new ScanSummary(repo.name, 0, 0, 0, "스캔 실패: " + e.getMessage());
        } finally {
            lock.unlock();
        }
    }

    @Async
    public void scanAndAnalyzeAsync(long repoId) {
        ScanSummary s = scan(repoId);
        if (s.added() > 0) analysis.processPending();
    }

    public void scanAll() {
        for (Repo r : repos.findActive()) scan(r.id);
    }

    /** post-commit 훅 알림. 등록된 저장소만 처리하고, 내보내기 저장소는 무시한다. */
    public String onHook(String path) {
        String norm = PathNormalizer.normalize(path);
        if (norm == null || norm.isBlank()) return "ignored: empty path";
        if (norm.equals(PathNormalizer.normalize(cfg.exportPath()))) return "ignored: export repository";
        Optional<Repo> match = repos.findActive().stream()
                .filter(r -> norm.equals(PathNormalizer.normalize(r.localPath)))
                .findFirst();
        if (match.isEmpty()) return "ignored: not registered";
        self.scanAndAnalyzeAsync(match.get().id);
        return "accepted: " + match.get().name;
    }
}
