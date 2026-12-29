package dev.logcraft.config;

import dev.logcraft.service.UsageService;
import dev.logcraft.support.PathUtil;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.MigrationInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * 백업으로 되돌리기. 켜져 있을 때는 {@link #prepare} 로 백업을 따로 풀어 확인만 하고,
 * 다음에 켤 때 스프링이 DB 를 열기 전에 {@link #beforeOpen} 이 DB 파일을 바꾼다. 설계와 이유는 docs/ARCHITECTURE.md '백업으로 되돌리기'.
 * <pre>
 *   READY     준비가 끝남. 지금 DB 는 그대로
 *   SWAPPING  파일을 옮기는 중. 이 상태로 꺼졌으면 previous 를 제자리로 돌린다
 *   DONE      끝남. 남은 파일만 지운다
 * </pre>
 * 원래 DB 를 되돌려 놓지 못하면 시작을 멈춘다. 그대로 켜면 빈 DB 가 새로 생긴다.
 */
public class DbRestore {

    private static final Logger log = LoggerFactory.getLogger(DbRestore.class);

    static final String READY = "READY", SWAPPING = "SWAPPING", DONE = "DONE";
    /** 바꾸기 직전 DB 를 담은 백업 이름의 끝. BackupService 의 이름 형식과 맞춘다 */
    public static final String BEFORE = "-before-restore";
    /** 되돌리기 전 백업을 남기는 개수 */
    public static final int KEEP_BEFORE = 3;
    private static final Set<String> ENTRIES = Set.of(AppHome.DB + ".mv.db", AppHome.LEGACY_DB + ".mv.db");
    private static final int WRONG_USER = 28000;

    private final Path home;
    private final Path dbBase;
    private final String user;
    private final Path dir;

    public DbRestore(Path home, Path dbBase, String user) {
        this.home = home;
        this.dbBase = dbBase;
        this.user = user;
        this.dir = home.resolve("restore");
    }

    /** 지금 실행 중인 프로그램의 데이터 폴더와 DB */
    public static DbRestore current() {
        Path home = AppHome.home();
        String db = System.getProperty("logcraft.db");
        return new DbRestore(home, db != null ? Path.of(db) : home.resolve("db").resolve(AppHome.DB),
                System.getProperty("logcraft.db-user", AppHome.DB));
    }

    /** 마지막 복원의 결과. backup 은 바꾸기 직전 DB 를 담은 백업 이름 (만들지 못했으면 빈 글) */
    public record Result(boolean ok, String name, String backup, String message) {}

    private Path dbFile() {
        return dbBase.resolveSibling(dbBase.getFileName() + ".mv.db");
    }

    private Path candidate() {
        return dir.resolve("candidate.mv.db");
    }

    private Path previous() {
        return dir.resolve("previous.mv.db");
    }

    private Path state() {
        return dir.resolve("state");
    }

    private Path result() {
        return dir.resolve("result");
    }

    // ------------------------------------------------------------ 켜져 있을 때: 준비

    /** 백업을 풀어 열리는지 확인하고, 다음에 켤 때 복원하도록 예약한다. 지금 DB 는 건드리지 않는다 */
    public void prepare(Path zip) throws IOException {
        cancel();
        Files.createDirectories(dir);
        try {
            extract(zip, candidate());
            check(dir.resolve("candidate"));
            write(state(), Map.of("phase", READY, "name", String.valueOf(zip.getFileName())));
        } catch (IOException | RuntimeException e) {
            cancel();
            throw e;
        }
        Files.deleteIfExists(result());
        log.info("다음에 켤 때 백업으로 되돌립니다: {}", zip.getFileName());
    }

    /** 예약한 백업 이름. 없으면 null */
    public String pending() {
        Properties p = read(state());
        return READY.equals(p.getProperty("phase")) ? p.getProperty("name") : null;
    }

    public void cancel() throws IOException {
        String phase = read(state()).getProperty("phase");
        // 켜져 있는 동안 남아 있을 수 있는 previous 는 끝난 복원의 것뿐이다 (다른 상태면 켤 때 이미 처리했다)
        if (Files.exists(previous()) && !DONE.equals(phase)) {
            throw new IllegalStateException("끝나지 않은 복원이 있습니다. 프로그램을 껐다 켠 뒤 다시 하세요");
        }
        if (READY.equals(phase)) Files.deleteIfExists(state());   // 풀던 파일을 지우다 멈춰도 예약이 남지 않게 먼저
        Files.deleteIfExists(previous());
        Files.deleteIfExists(state());
        deleteDb(candidate());
    }

    public Result lastResult() {
        Properties p = read(result());
        if (p.isEmpty()) return null;
        return new Result("true".equals(p.getProperty("ok")), p.getProperty("name", ""), p.getProperty("backup", ""), p.getProperty("message", ""));
    }

    public void dismissResult() throws IOException {
        Files.deleteIfExists(result());
    }

    // ------------------------------------------------------------ 켤 때: 바꾸기

    /** DB 를 열기 전에 부른다. 예약이 없으면 아무것도 하지 않는다 */
    public void beforeOpen() {
        if (!Files.isDirectory(dir)) return;
        try (FileChannel c = FileChannel.open(dir.resolve("lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock only = tryLock(c)) {
            if (only == null) throw new IllegalStateException("다른 logCraft가 백업으로 되돌리는 중입니다. 잠시 뒤 다시 실행하세요");
            resume();
        } catch (IOException e) {
            // 되돌릴 원래 DB 가 남아 있으면 켜지 않는다: 지금 쓴 글이 다음에 켤 때 원래 DB 로 덮인다
            if (Files.exists(previous()) && !DONE.equals(read(state()).getProperty("phase"))) throw stuck(e);
            log.warn("백업으로 되돌리기를 처리하지 못해 지금 DB로 켭니다", e);
        }
    }

    private void resume() throws IOException {
        Properties p = read(state());
        String phase = p.getProperty("phase", ""), name = p.getProperty("name", "");
        if (DONE.equals(phase)) {
            finish();
        } else if (SWAPPING.equals(phase) || (Files.exists(previous()) && !Files.exists(dbFile()))) {
            rollback();
            fail(name, "", "도중에 프로그램이 꺼졌습니다");
        } else if (READY.equals(phase)) {
            swap(name);
        } else if (Files.exists(previous()) && Files.exists(state())) {
            throw new IOException("복원 상태를 읽지 못했습니다: " + state());
        }
    }

    private void swap(String name) throws IOException {
        String backup = "";
        try {
            if (!Files.exists(dbFile())) throw new IllegalStateException("지금 DB 파일이 없습니다");
            // 백업부터 옮길 때까지 잠가 둔다: 그 사이에 누가 열어 쓴 글은 백업에도 되돌린 DB 에도 남지 않는다.
            // 잠근 파일도 옮길 수 있다 (자바는 Windows 에서도 이름 바꾸기를 막지 않게 연다). 읽기는 잠근 통로로만 한다
            try (FileChannel now = FileChannel.open(dbFile(), StandardOpenOption.READ, StandardOpenOption.WRITE); FileLock l = tryLock(now)) {
                if (l == null) {
                    log.info("DB를 다른 logCraft가 쓰고 있어 백업으로 되돌리지 않습니다. 끄고 다시 켜면 되돌립니다");
                    return;
                }
                backup = backupNow(now);
                check(dir.resolve("candidate"));   // 준비한 뒤에 프로그램 버전이 바뀌었을 수 있다
                keepSettings(now);
                write(state(), Map.of("phase", SWAPPING, "name", name));
                step("before-move");
                move(dbFile(), previous());
                step("between-moves");
                move(candidate(), dbFile());
            }
            step("after-moves");
            check(dbBase);
            step("checked");
        } catch (IOException | RuntimeException e) {
            log.warn("백업 {} 으로 되돌리지 못했습니다. 원래 DB로 켭니다", name, e);
            rollback();
            fail(name, backup, e instanceof IllegalArgumentException || e instanceof IllegalStateException
                    ? e.getMessage() : "파일을 읽거나 옮기지 못했습니다 (" + e.getClass().getSimpleName() + ")");
            return;
        }
        // 여기서부터는 되돌리지 않는다: DONE 을 적지 못했으면 다음에 켤 때 원래 DB 로 돌아가므로 지금 멈춘다
        try {
            write(state(), Map.of("phase", DONE, "name", name));
        } catch (IOException e) {
            rollback();
            fail(name, backup, "복원 상태를 저장하지 못했습니다");
            return;
        }
        log.info("백업 {} 으로 되돌렸습니다. 바꾸기 전 DB: {}", name, backup);
        writeResult(new Result(true, name, backup, ""));
        finish();
        pruneBefore(backup);
    }

    /** 원래 DB 를 제자리에. 돌려놓지 못하면 빈 DB 로 켜지지 않게 시작을 멈춘다 */
    private void rollback() {
        if (!Files.exists(previous())) return;   // 옮기기 전: 원래 DB 가 그대로 있다
        try {
            if (Files.exists(dbFile()) && inUse(dbFile())) throw new IOException("DB 파일을 다른 프로그램이 쓰고 있습니다");
            move(previous(), dbFile());
        } catch (IOException e) {
            throw stuck(e);
        }
    }

    private IllegalStateException stuck(IOException e) {
        return new IllegalStateException("백업으로 되돌리다 실패했고 원래 DB를 제자리에 두지 못해 시작을 멈췄습니다. 데이터는 그대로 있습니다: "
                + previous() + " — 다른 logCraft를 끄고 다시 실행하면 되돌립니다. 직접 하려면 이 파일을 " + dbFile() + " 로 옮기세요", e);
    }

    private void fail(String name, String backup, String why) {
        writeResult(new Result(false, name, backup, why));
        finish();
    }

    /** 남은 파일을 지운다. 상태 파일은 맨 뒤에: 다 지우지 못했으면 다음에 켤 때 이어서 지운다 */
    private void finish() {
        try {
            if (DONE.equals(read(state()).getProperty("phase"))) Files.deleteIfExists(previous());
            deleteDb(candidate());
            deleteDb(dir.resolve("settings.mv.db"));
            Files.deleteIfExists(state());
        } catch (IOException e) {
            log.warn("복원에 쓴 파일을 지우지 못했습니다. 다음에 켤 때 다시 지웁니다: {}", e.toString());
        }
    }

    private void writeResult(Result r) {
        try {
            write(result(), Map.of("ok", String.valueOf(r.ok()), "name", r.name(), "backup", r.backup(), "message", String.valueOf(r.message())));
        } catch (IOException e) {
            log.warn("복원 결과를 남기지 못했습니다: {}", e.toString());
        }
    }

    /** 바꾸기 직전 DB 파일을 그대로 zip 으로. 다시 읽어 같은지 본 뒤에만 이름을 붙인다 */
    private String backupNow(FileChannel db) throws IOException {
        Path folder = home.resolve("backup");
        Path tmp = folder.resolve("before-restore.tmp");
        try {
            Files.createDirectories(folder);
            CRC32 crc = new CRC32();
            long size = 0;
            try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(tmp))) {
                out.putNextEntry(new ZipEntry(AppHome.DB + ".mv.db"));
                ByteBuffer b = ByteBuffer.allocate(1 << 16);
                for (int n; (n = db.read(b, size)) >= 0; b.clear()) {
                    out.write(b.array(), 0, n);
                    crc.update(b.array(), 0, n);
                    size += n;
                }
                out.closeEntry();
            }
            try (FileChannel c = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                c.force(true);
            }
            CRC32 again = new CRC32();
            long read = 0;
            try (ZipInputStream in = new ZipInputStream(Files.newInputStream(tmp))) {
                if (in.getNextEntry() == null) throw new IOException("빈 zip");
                byte[] b = new byte[1 << 16];
                for (int n; (n = in.read(b)) >= 0; read += n) again.update(b, 0, n);
            }
            if (read != size || again.getValue() != crc.getValue()) throw new IOException("백업이 원본과 다릅니다");
            // 이름은 초 단위다. 이미 있으면 덮어쓰지 않고 다음 초의 이름을 쓴다
            for (LocalDateTime t = LocalDateTime.now(); ; t = t.plusSeconds(1)) {
                String name = AppHome.DB + "-" + t.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + BEFORE + ".zip";
                if (Files.exists(folder.resolve(name))) continue;
                Files.move(tmp, folder.resolve(name));
                return name;
            }
        } catch (IOException e) {
            log.warn("바꾸기 전 백업 실패", e);
            throw new IllegalStateException("지금 DB를 먼저 백업하지 못했습니다. 디스크 공간과 백업 폴더(" + folder + ")를 확인하세요", e);
        }
    }

    /** 되돌린 뒤에만 정리한다: 실패했을 때는 고른 백업이 지워지면 안 된다. 지우지 못해도 다음 백업 때 다시 한다 */
    private void pruneBefore(String justMade) {
        Path folder = home.resolve("backup");
        try (Stream<Path> all = Files.list(folder)) {
            pruneBackups(all.filter(f -> f.toString().endsWith(BEFORE + ".zip")).toList(), KEEP_BEFORE, folder.resolve(justMade));
        } catch (IOException e) {
            log.warn("오래된 되돌리기 전 백업을 정리하지 못했습니다: {}", e.toString());
        }
    }

    /**
     * 최근 keep 개만 남긴다. 방금 만든 것은 시각과 관계없이 남긴다.
     * PC 시계를 뒤로 돌리면 전에 만든 백업이 지금보다 늦은 시각으로 남는데, 그것들은 가장 오래된 것으로 친다.
     */
    public static void pruneBackups(List<Path> all, int keep, Path justMade) {
        long now = System.currentTimeMillis() + 60_000;   // 파일 시스템의 시각이 조금 다를 수 있다
        record Aged(Path file, long time) {}
        List<Aged> others = new ArrayList<>();
        for (Path p : all) {
            if (p.equals(justMade)) continue;
            long t = p.toFile().lastModified();
            others.add(new Aged(p, t > now ? Long.MIN_VALUE : t));
        }
        others.sort(Comparator.comparingLong(Aged::time).thenComparing(Aged::file).reversed());
        for (Aged a : others.subList(Math.min(keep - 1, others.size()), others.size())) {
            try {
                Files.deleteIfExists(a.file());
            } catch (IOException e) {
                log.warn("오래된 백업을 지우지 못했습니다: {}", e.toString());
            }
        }
    }

    // ------------------------------------------------------------ 백업 확인

    private static void extract(Path zip, Path to) throws IOException {
        boolean found = false;
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
            for (ZipEntry e; (e = in.getNextEntry()) != null; found = true) {
                if (found || !ENTRIES.contains(e.getName())) throw new IllegalArgumentException("logCraft 백업 파일이 아닙니다: " + zip.getFileName());
                Files.copy(in, to);   // 끝까지 읽으면서 CRC 도 확인된다
            }
        } catch (java.util.zip.ZipException | java.io.EOFException e) {
            throw new IllegalArgumentException("백업 파일이 깨졌습니다: " + zip.getFileName(), e);
        }
        if (!found) throw new IllegalArgumentException("백업 파일이 깨졌거나 비어 있습니다: " + zip.getFileName());
    }

    /** 이 프로그램이 쓸 수 있는 온전한 DB 인지 끝까지 읽어 본다. 예전 버전이면 새 마이그레이션도 적용한다 */
    void check(Path base) {
        try {
            ensureUser(base);
            Flyway flyway = Flyway.configure().dataSource(url(base), user, user).locations("classpath:db/migration").load();
            if (flyway.info().current() == null) throw new IllegalArgumentException("logCraft 기록이 들어 있지 않은 백업입니다");
            for (MigrationInfo m : flyway.info().all()) {
                if (m.getState().isFailed()) throw new IllegalArgumentException("업그레이드가 끝나지 않은 DB의 백업이라 쓸 수 없습니다");
                if (m.getState().isApplied() && !m.getState().isResolved()) {
                    throw new IllegalArgumentException("더 새 버전의 logCraft로 만든 백업입니다. logCraft를 업데이트한 뒤 복원하세요");
                }
            }
            flyway.migrate();
            readAll(base);
        } catch (SQLException | FlywayException e) {
            throw new IllegalArgumentException("백업 안의 DB를 열 수 없습니다. 다른 백업을 고르세요", e);
        }
    }

    /** 예전 이름(careerlog) 때의 백업에는 지금 계정이 없다 */
    private void ensureUser(Path base) throws SQLException {
        try (Connection c = open(base, user)) {
            return;
        } catch (SQLException e) {
            if (e.getErrorCode() != WRONG_USER) throw e;
        }
        String other = user.equals(AppHome.DB) ? AppHome.LEGACY_DB : AppHome.DB;
        try (Connection c = open(base, other); Statement s = c.createStatement()) {
            s.execute("CREATE USER IF NOT EXISTS " + user + " PASSWORD '" + user + "' ADMIN");
        }
    }

    private void readAll(Path base) throws SQLException {
        try (Connection c = open(base, user); Statement s = c.createStatement()) {
            List<String> tables = new ArrayList<>();
            try (ResultSet r = s.executeQuery("SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE'")) {
                while (r.next()) tables.add(r.getString(1));
            }
            for (String t : tables) {
                try (ResultSet r = s.executeQuery("SELECT * FROM \"" + t.replace("\"", "\"\"") + "\"")) {
                    int n = r.getMetaData().getColumnCount();
                    while (r.next()) for (int i = 1; i <= n; i++) r.getObject(i);
                }
            }
        }
    }

    // ------------------------------------------------------------ 되돌리지 않는 것

    private record Rule(String pattern, boolean regex) {}

    /**
     * 앱 설정은 지금 것을 쓰고 정제 규칙은 합친다. 통째로 되돌리면 코드를 보낼 AI 나 가릴 이름이 예전으로 돌아간다.
     * 고객사명·내보내기 포함 표시와 지웠던 저장소는 되살아나므로, 자동 내보내기는 끄고 자동 분석은 오늘 쉰다.
     */
    private void keepSettings(FileChannel db) throws IOException {
        Path copy = dir.resolve("settings.mv.db");
        deleteDb(copy);
        try (FileChannel out = FileChannel.open(copy, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            for (long at = 0, size = db.size(); at < size; ) at += db.transferTo(at, size - at, out);
        }
        // 원본은 열지 않는다: 열기만 해도 파일이 바뀐다
        Map<String, String> settings = new LinkedHashMap<>();
        Map<Rule, String> rules = new LinkedHashMap<>();
        try {
            try (Connection now = open(dir.resolve("settings"), user); Statement s = now.createStatement()) {
                try (ResultSet r = s.executeQuery("SELECT setting_key, setting_value FROM app_setting")) {
                    while (r.next()) settings.put(r.getString(1), r.getString(2));
                }
                readRules(s, rules);
            }
            settings.put("cfg." + RuntimeConfig.Keys.EXPORT_ENABLED, "false");
            settings.put(UsageService.MANUAL_PAUSE, LocalDate.now().plusDays(1).toString());
            try (Connection c = open(dir.resolve("candidate"), user); Statement s = c.createStatement()) {
                c.setAutoCommit(false);
                readRules(s, rules);   // 같은 말이면 먼저 넣은 지금 규칙이 남는다
                s.executeUpdate("DELETE FROM app_setting");
                s.executeUpdate("DELETE FROM mask_rule");
                try (PreparedStatement p = c.prepareStatement("INSERT INTO app_setting (setting_key, setting_value) VALUES (?, ?)")) {
                    for (Map.Entry<String, String> e : settings.entrySet()) {
                        p.setString(1, e.getKey());
                        p.setString(2, e.getValue());
                        p.executeUpdate();
                    }
                }
                try (PreparedStatement p = c.prepareStatement("INSERT INTO mask_rule (pattern, replacement, is_regex) VALUES (?, ?, ?)")) {
                    for (Map.Entry<Rule, String> e : rules.entrySet()) {
                        p.setString(1, e.getKey().pattern());
                        p.setString(2, e.getValue());
                        p.setBoolean(3, e.getKey().regex());
                        p.executeUpdate();
                    }
                }
                c.commit();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("지금 설정과 정제 규칙을 옮기지 못했습니다", e);
        }
        deleteDb(copy);
    }

    private static void readRules(Statement s, Map<Rule, String> into) throws SQLException {
        try (ResultSet r = s.executeQuery("SELECT pattern, is_regex, replacement FROM mask_rule ORDER BY id")) {
            while (r.next()) into.putIfAbsent(new Rule(r.getString(1), r.getBoolean(2)), r.getString(3));
        }
    }

    // ------------------------------------------------------------ 도우미

    /** application.yml 의 주소와 같은 설정. 없는 파일을 새로 만들지 않는다 */
    private static String url(Path base) {
        return "jdbc:h2:file:" + base.toAbsolutePath().toString().replace('\\', '/')
                + ";DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;MAX_COMPACT_TIME=0;IFEXISTS=TRUE";
    }

    private static Connection open(Path base, String user) throws SQLException {
        return DriverManager.getConnection(url(base), user, user);
    }

    /** H2 는 연 DB 파일을 잠근다. 잠글 수 없으면 누가 쓰고 있는 것이다 */
    static boolean inUse(Path file) throws IOException {
        if (!Files.exists(file)) return false;
        try (FileChannel c = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE); FileLock l = tryLock(c)) {
            return l == null;
        }
    }

    private static FileLock tryLock(FileChannel c) throws IOException {
        try {
            return c.tryLock();
        } catch (OverlappingFileLockException e) {
            return null;   // 이 프로세스 안에서 열려 있다
        }
    }

    /** 백신·색인 프로그램이 잠깐 잡고 있을 수 있어 몇 번 다시 해 본다 (Windows) */
    void move(Path from, Path to) throws IOException {
        for (int i = 1; ; i++) {
            try {
                Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
                return;
            } catch (IOException e) {
                if (i == 10 || !Files.exists(from)) throw e;
                try {
                    Thread.sleep(200);
                } catch (InterruptedException x) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    /** 시험에서 이 자리에서 꺼진 것처럼 만든다 */
    void step(String name) {
    }

    private static void deleteDb(Path mv) throws IOException {
        Files.deleteIfExists(mv);
        Path name = mv.getFileName();
        if (name != null) Files.deleteIfExists(PathUtil.parentOf(mv).resolve(name.toString().replace(".mv.db", ".trace.db")));
    }

    private static void write(Path file, Map<String, String> values) throws IOException {
        Properties p = new Properties();
        p.putAll(values);
        StringWriter w = new StringWriter();
        p.store(w, null);
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try (FileChannel c = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            ByteBuffer b = StandardCharsets.UTF_8.encode(w.toString());
            while (b.hasRemaining()) c.write(b);
            c.force(true);
        }
        Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static Properties read(Path file) {
        Properties p = new Properties();
        try {
            if (Files.exists(file)) p.load(new StringReader(Files.readString(file, StandardCharsets.UTF_8)));
        } catch (IOException | IllegalArgumentException e) {
            log.warn("복원 상태를 읽지 못했습니다 ({}): {}", file, e.toString());
        }
        return p;
    }
}