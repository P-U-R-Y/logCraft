package dev.logcraft.service;

import java.util.regex.Pattern;
import dev.logcraft.config.AppHome;
import dev.logcraft.config.DbRestore;
import dev.logcraft.support.FailureLog;
import dev.logcraft.support.UserMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * DB 백업. 프로그램이 켜진 상태에서도 H2 의 BACKUP 명령으로 안전하게 zip 을 만든다.
 * 매일 처음 켜질 때 한 번 자동으로 만들고, 최근 14개만 남긴다.
 * 되돌리기 직전에 만든 백업(-before-restore)은 따로 세어, 자동 백업에 밀려나지 않게 한다.
 */
@Service
public class BackupService {

    private static final Logger log = LoggerFactory.getLogger(BackupService.class);
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final int KEEP = 14;
    private static final int KEEP_BEFORE_RESTORE = 3;
    private static final String PREFIX = "logcraft-";
    /** 새 이름(logcraft-)과 예전 이름(careerlog-) 백업 모두 */
    private static final Pattern NAME = Pattern.compile("(logcraft|careerlog)-\\d{8}-\\d{6}(" + DbRestore.BEFORE + ")?\\.zip");

    private final JdbcTemplate jdbc;
    private final Path dir = AppHome.home().resolve("backup");

    public BackupService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record BackupFile(String name, long bytes, long modified) {
        /** 백업으로 되돌리기 직전의 DB */
        public boolean beforeRestore() {
            return name.endsWith(DbRestore.BEFORE + ".zip");
        }
    }

    public Path directory() {
        return dir;
    }

    public synchronized BackupFile create() throws Exception {
        Files.createDirectories(dir);
        Path target = dir.resolve(PREFIX + LocalDateTime.now().format(TS) + ".zip");
        jdbc.execute("BACKUP TO '" + target.toAbsolutePath().toString().replace("'", "''") + "'");
        prune();
        lastError = null;
        log.info("DB 백업: {}", target);
        File f = target.toFile();
        return new BackupFile(f.getName(), f.length(), f.lastModified());
    }

    private volatile String lastError;

    /** 마지막 자동 백업이 실패한 이유. 성공하면 null */
    public String lastError() {
        return lastError;
    }

    /** 오늘 만든 백업이 없으면 하나 만든다. @return 오늘 백업이 있으면 true */
    public boolean dailyIfMissing() {
        String today = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        if (list().stream().anyMatch(b -> !b.beforeRestore() && b.name().contains("-" + today + "-"))) {
            lastError = null;
            return true;
        }
        try {
            create();
            return true;
        } catch (Exception e) {
            FailureLog.warn(log, "자동 백업 실패", e);
            lastError = e instanceof java.io.IOException ? "백업 폴더에 쓸 수 없습니다: " + dir : UserMessages.of(e);
            return false;
        }
    }

    public List<BackupFile> list() {
        File[] files = dir.toFile().listFiles((d, n) -> NAME.matcher(n).matches());
        if (files == null) return List.of();
        List<BackupFile> out = new ArrayList<>();
        for (File f : files) out.add(new BackupFile(f.getName(), f.length(), f.lastModified()));
        out.sort(Comparator.comparing(BackupFile::modified).reversed());
        return out;
    }

    /** 이름이 백업 파일 형식일 때만 경로를 돌려준다 (다운로드용) */
    public Optional<Path> resolve(String name) {
        if (name == null || !NAME.matcher(name).matches()) return Optional.empty();
        Path p = dir.resolve(name);
        return Files.exists(p) ? Optional.of(p) : Optional.empty();
    }

    // ------------------------------------------------------------ 백업으로 되돌리기

    /** 고른 백업을 확인하고 다음에 켤 때 되돌리도록 예약한다. 백업 정리와 겹치지 않게 create 와 한 번에 하나씩 */
    public synchronized void reserveRestore(String name) throws Exception {
        Path zip = resolve(name).orElseThrow(() -> new IllegalArgumentException("백업 파일을 찾을 수 없습니다"));
        DbRestore.current().prepare(zip);
    }

    public synchronized void cancelRestore() throws Exception {
        DbRestore.current().cancel();
    }

    /** 예약한 백업 이름. 없으면 null */
    public String pendingRestore() {
        return DbRestore.current().pending();
    }

    /** 마지막으로 되돌린 결과. 없거나 확인했으면 null */
    public DbRestore.Result restoreResult() {
        return DbRestore.current().lastResult();
    }

    public void dismissRestoreResult() throws Exception {
        DbRestore.current().dismissResult();
    }

    private void prune() {
        prune(list().stream().filter(b -> !b.beforeRestore()).toList(), KEEP);
        prune(list().stream().filter(BackupFile::beforeRestore).toList(), KEEP_BEFORE_RESTORE);
    }

    private void prune(List<BackupFile> all, int keep) {
        for (int i = keep; i < all.size(); i++) {
            try {
                Files.deleteIfExists(dir.resolve(all.get(i).name()));
            } catch (Exception ignore) {
            }
        }
    }
}
