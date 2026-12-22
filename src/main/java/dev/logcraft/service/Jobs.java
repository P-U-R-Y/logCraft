package dev.logcraft.service;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.domain.ExportLog;
import dev.logcraft.mapper.SettingsMapper;
import dev.logcraft.domain.Status;
import dev.logcraft.config.AccessToken;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import dev.logcraft.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 주기 작업: 30분 주기 스캔, 1분 주기 분석, 하루 1회 내보내기 */
@Component
public class Jobs {

    private static final Logger log = LoggerFactory.getLogger(Jobs.class);
    private final ScanService scan;
    private final AnalysisService analysis;
    private final ExportService export;
    private final AppProperties app;
    private final int port;
    private final boolean openBrowser;

    private final BackupService backup;
    private final EnvironmentProbe probe;
    private final SettingsMapper settings;
    private final JobService jobs;
    private final RuntimeConfig cfg;
    private final RepoService repos;
    private final AccessToken token;

    public Jobs(EnvironmentProbe probe, SettingsMapper settings, BackupService backup, JobService jobs, RuntimeConfig cfg,
                ScanService scan, AnalysisService analysis, ExportService export, AppProperties app,
                RepoService repos, AccessToken token,
                @Value("${server.port}") int port, @Value("${app.open-browser:true}") boolean openBrowser) {
        this.repos = repos;
        this.token = token;
        this.backup = backup;
        this.probe = probe;
        this.settings = settings;
        this.jobs = jobs;
        this.cfg = cfg;
        this.scan = scan;
        this.analysis = analysis;
        this.export = export;
        this.app = app;
        this.port = port;
        this.openBrowser = openBrowser;
    }

    @Async
    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        String url = "http://127.0.0.1:" + port;
        log.info("============================================================");
        log.info(" logCraft가 켜졌습니다: {}", url);
        log.info(" 이 창을 닫으면 프로그램도 꺼집니다.");
        log.info("============================================================");
        // 토큰이 붙은 주소는 콘솔에만 (로그 파일에는 남기지 않는다). 처음 여는 브라우저는 이 주소로 쿠키를 받는다
        // 콘솔 로그와 같은 UTF-8 로 쓴다 (System.out 은 PC 의 기본 인코딩이라 한글이 깨질 수 있다)
        consoleUtf8(" 처음 여는 브라우저는 이 주소로: " + url + "/?" + AccessToken.PARAM + "=" + token.value());
        openBrowser(url + "/?" + AccessToken.PARAM + "=" + token.issueTicket());   // 명령줄에 남으므로 일회용으로
        int upgraded = repos.upgradeHooks();
        if (upgraded > 0) log.info("저장소 {}개의 커밋 훅을 접근 토큰을 보내는 새 버전으로 바꿨습니다", upgraded);
        autoSetup();
        int revived = analysis.reviveEngineFailures();
        if (revived > 0) log.info("LLM 설정 문제로 실패했던 커밋 {}개를 다시 분석 대기로 돌렸습니다", revived);
        if (app.scan().scanOnStartup()) scan.scanAll();
    }

    /** 표준 출력을 UTF-8 로 (닫지 않는다: 닫으면 표준 출력 자체가 닫힌다) */
    private static final PrintStream CONSOLE_UTF8 = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);

    private static void consoleUtf8(String line) {
        CONSOLE_UTF8.println(line);
    }

    /** 엔진을 직접 정한 적이 없으면, 이 PC 에 있는 AI 도구를 찾아 추천 설정을 적용한다 */
    private void autoSetup() {
        if (cfg.engineChosen()) return;
        try {
            EnvironmentProbe.Report r = probe.report(true);
            if (r.recommended() == null) {
                log.warn("쓸 수 있는 AI 도구(Claude Code, Codex, API 키, Ollama)를 찾지 못했습니다. 설정 화면의 안내를 확인하세요");
                return;
            }
            log.info("AI 도구 자동 설정: {}", probe.apply(r, false));
        } catch (Exception e) {
            log.warn("AI 도구 자동 설정 실패: {}", e.getMessage());
        }
    }

    /** Windows면 기본 브라우저로 화면을 연다 */
    private void openBrowser(String url) {
        if (!openBrowser) return;
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) return;
        try {
            new ProcessBuilder("cmd", "/c", "start", "", url).start();
        } catch (Exception e) {
            log.info("브라우저를 자동으로 열지 못했습니다. 직접 {} 을 여세요", url);
        }
    }

    @Scheduled(initialDelayString = "${app.scan.interval-ms}", fixedDelayString = "${app.scan.interval-ms}")
    public void periodicScan() {
        scan.scanAll();
    }

    @Scheduled(initialDelay = 30_000, fixedDelayString = "${app.analysis.interval-ms}")
    public void periodicAnalysis() {
        int n = analysis.processPending();
        if (n > 0) log.info("커밋 {}개 분석 완료", n);
    }

    private volatile LocalDate lastExportDate;
    private volatile LocalDate lastBackupDate;

    /**
     * 1분마다: 설정 화면에서 정한 시각이 되면 하루 한 번 내보내기, 날짜가 바뀌면 하루 한 번 DB 백업.
     * (설정 화면에서 시각을 바꾸면 다시 켜지 않아도 바로 적용된다)
     */
    @Scheduled(initialDelay = 60_000, fixedDelay = 60_000)
    public void everyMinute() {
        LocalDate today = LocalDate.now();
        if (!today.equals(lastBackupDate)) {
            backup.dailyIfMissing();
            lastBackupDate = today;
        }
        if (lastExportDate == null) {
            // 다시 켰을 때 오늘 이미 내보냈으면 또 하지 않는다
            lastExportDate = settings.recentExports().stream()
                    .filter(l -> !Status.Export.FAILED.equals(l.status))
                    .map(l -> l.exportedAt.toLocalDate()).filter(today::equals).findFirst().orElse(null);
        }
        if (!cfg.exportEnabled() || today.equals(lastExportDate)) return;
        String now = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"));
        if (now.compareTo(cfg.exportTime()) < 0) return; // 아직 시각 전
        lastExportDate = today;
        jobs.submit("자동 내보내기", p -> {
            p.resultUrl("/settings");
            ExportLog l = export.export();
            if (Status.Export.FAILED.equals(l.status)) throw new IllegalStateException(l.message);
            return l.message;
        });
    }
}
