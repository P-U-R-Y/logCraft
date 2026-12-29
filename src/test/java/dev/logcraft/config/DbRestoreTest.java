package dev.logcraft.config;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 백업으로 되돌리기: 어디서 실패하거나 꺼져도 원래 DB 나 되돌린 DB 하나가 온전히 남는지 */
class DbRestoreTest {

    static final class PowerOff extends Error {
    }

    @TempDir Path home;
    Path db, dbFile, zip;

    @BeforeEach
    void 백업_뒤에_기록을_더_쓴다() throws Exception {
        db = home.resolve("db").resolve("logcraft");
        dbFile = home.resolve("db").resolve("logcraft.mv.db");
        Files.createDirectories(home.resolve("backup"));
        zip = home.resolve("backup").resolve("logcraft-20261201-090000.zip");
        migrate(db, "logcraft", null);
        sql(db, "INSERT INTO repository (id, name, local_path, export_name) VALUES (1, 'shop', '/w/shop', 'shop')",
                "INSERT INTO work_item (id, repository_id, title) VALUES (1, 1, '백업 때 작업')",
                "INSERT INTO mask_rule (pattern, replacement) VALUES ('ACME', '예전 말')",
                "INSERT INTO mask_rule (pattern, replacement) VALUES ('BETA', '백업에만 있는 규칙')",
                "INSERT INTO app_setting (setting_key, setting_value) VALUES ('cfg.commit-engine', 'claude-cli')",
                "BACKUP TO '" + zip.toString().replace("'", "''") + "'",
                "UPDATE work_item SET title = '지금 작업'",
                "UPDATE mask_rule SET replacement = '지금 말' WHERE pattern = 'ACME'",
                "DELETE FROM mask_rule WHERE pattern = 'BETA'",
                "INSERT INTO mask_rule (pattern, replacement, is_regex) VALUES ('GAMMA', '새 규칙', TRUE)",
                "UPDATE app_setting SET setting_value = 'ollama' WHERE setting_key = 'cfg.commit-engine'",
                "INSERT INTO app_setting (setting_key, setting_value) VALUES ('cfg.export-enabled', 'true')");
    }

    DbRestore restore() {
        return new DbRestore(home, db, "logcraft");
    }

    /** 이 단계에서 전원이 꺼진 것처럼 */
    DbRestore offAt(String at) {
        return new DbRestore(home, db, "logcraft") {
            @Override
            void step(String name) {
                if (name.equals(at)) throw new PowerOff();
            }
        };
    }

    static void migrate(Path base, String user, String target) {
        var c = Flyway.configure().dataSource(url(base), user, user).locations("classpath:db/migration");
        if (target != null) c = c.target(target);
        c.load().migrate();
    }

    static String url(Path base) {
        return "jdbc:h2:file:" + base.toString().replace('\\', '/') + ";DATABASE_TO_LOWER=TRUE;MAX_COMPACT_TIME=0";
    }

    static void sql(Path base, String... all) throws SQLException {
        try (Connection c = DriverManager.getConnection(url(base), "logcraft", "logcraft"); Statement s = c.createStatement()) {
            for (String q : all) s.execute(q);
        }
    }

    static List<String> rows(Path base, String q) throws SQLException {
        try (Connection c = DriverManager.getConnection(url(base), "logcraft", "logcraft"); ResultSet r = c.createStatement().executeQuery(q)) {
            List<String> out = new ArrayList<>();
            while (r.next()) out.add(r.getString(1));
            return out;
        }
    }

    String title() throws SQLException {
        return rows(db, "SELECT title FROM work_item").get(0);
    }

    List<Path> safetyCopies() throws IOException {
        try (Stream<Path> s = Files.list(home.resolve("backup"))) {
            return s.filter(p -> p.toString().endsWith("-before-restore.zip")).toList();
        }
    }

    void assertNothingLeft() {
        for (String f : List.of("state", "candidate.mv.db", "previous.mv.db", "settings.mv.db")) assertThat(home.resolve("restore").resolve(f)).doesNotExist();
    }

    // ------------------------------------------------------------ 되돌리기

    @Test
    void 켤_때_고른_백업으로_바뀌고_바꾸기_전_기록으로도_다시_되돌릴_수_있다() throws Exception {
        byte[] before = Files.readAllBytes(dbFile);
        restore().prepare(zip);
        assertThat(restore().pending()).isEqualTo(zip.getFileName().toString());
        assertThat(Files.readAllBytes(dbFile)).as("예약만으로는 바뀌지 않는다").isEqualTo(before);

        restore().beforeOpen();
        assertThat(title()).isEqualTo("백업 때 작업");
        assertNothingLeft();
        DbRestore.Result r = restore().lastResult();
        assertThat(r.ok()).isTrue();
        assertThat(safetyCopies()).extracting(p -> p.getFileName().toString()).containsExactly(r.backup());

        restore().beforeOpen();   // 다음에 켤 때는 아무 일도 없다
        assertThat(title()).isEqualTo("백업 때 작업");

        restore().prepare(safetyCopies().get(0));
        restore().beforeOpen();
        assertThat(title()).isEqualTo("지금 작업");
    }

    @Test
    void 밖으로_나가는_설정은_지금_것을_쓰고_정제_규칙은_합친다() throws Exception {
        restore().prepare(zip);
        restore().beforeOpen();
        assertThat(rows(db, "SELECT pattern || '=' || replacement || '/' || is_regex FROM mask_rule ORDER BY id"))
                .containsExactly("ACME=지금 말/FALSE", "GAMMA=새 규칙/TRUE", "BETA=백업에만 있는 규칙/FALSE");
        String get = "SELECT setting_value FROM app_setting WHERE setting_key = ";
        assertThat(rows(db, get + "'cfg.commit-engine'")).containsExactly("ollama");
        assertThat(rows(db, get + "'cfg.export-enabled'")).containsExactly("false");
        assertThat(rows(db, get + "'auto_paused'")).containsExactly(LocalDate.now().plusDays(1).toString());
    }

    @Test
    void 예전_이름과_예전_버전의_백업도_되돌린다() throws Exception {
        Path old = home.resolve("old").resolve("careerlog");
        migrate(old, "careerlog", "2");
        try (Connection c = DriverManager.getConnection(url(old), "careerlog", "careerlog"); Statement s = c.createStatement()) {
            s.execute("INSERT INTO repository (id, name, local_path, export_name) VALUES (1, 'shop', '/w/shop', 'shop')");
            s.execute("INSERT INTO work_item (id, repository_id, title) VALUES (1, 1, '예전 작업')");
        }
        Path oldZip = zipOf("careerlog-20260101-090000.zip", "careerlog.mv.db", Files.readAllBytes(home.resolve("old").resolve("careerlog.mv.db")));
        restore().prepare(oldZip);
        restore().beforeOpen();
        assertThat(restore().lastResult().ok()).isTrue();
        assertThat(title()).isEqualTo("예전 작업");
    }

    @Test
    void 취소하면_그대로_켜진다() throws Exception {
        restore().prepare(zip);
        restore().cancel();
        assertThat(restore().pending()).isNull();
        restore().beforeOpen();
        assertThat(title()).isEqualTo("지금 작업");
        assertThat(restore().lastResult()).isNull();
        assertNothingLeft();
    }

    // ------------------------------------------------------------ 쓸 수 없는 백업

    Path zipOf(String name, String entry, byte[] content) throws IOException {
        Path z = home.resolve("backup").resolve(name);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(z))) {
            out.putNextEntry(new ZipEntry(entry));
            out.write(content);
            out.closeEntry();
        }
        return z;
    }

    void refused(Path bad, String why) throws Exception {
        byte[] before = Files.readAllBytes(dbFile);
        assertThatThrownBy(() -> restore().prepare(bad)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining(why);
        assertThat(restore().pending()).isNull();
        assertNothingLeft();
        restore().beforeOpen();
        assertThat(Files.readAllBytes(dbFile)).isEqualTo(before);
    }

    @Test
    void 온전하지_않거나_logCraft_것이_아닌_백업은_거절한다() throws Exception {
        byte[] good = Files.readAllBytes(zip);
        Path cut = home.resolve("backup").resolve("cut.zip");
        Files.write(cut, Arrays.copyOf(good, good.length / 2));
        refused(cut, "깨졌");
        Path flipped = home.resolve("backup").resolve("flipped.zip");
        byte[] b = good.clone();
        for (int i = b.length / 2; i < b.length / 2 + 64; i++) b[i] ^= 0x55;
        Files.write(flipped, b);
        refused(flipped, "깨졌");
        Files.writeString(cut, "zip 이 아님");
        refused(cut, "깨졌");
        refused(zipOf("other.zip", "../logcraft.mv.db", new byte[]{1}), "logCraft 백업 파일이 아닙니다");
        refused(zipOf("garbage.zip", "logcraft.mv.db", new byte[20_000]), "열 수 없습니다");
        assertThat(home.resolve("logcraft.mv.db")).doesNotExist();
    }

    @Test
    void 더_새_버전이나_다른_프로그램의_DB_는_거절한다() throws Exception {
        Path other = home.resolve("other").resolve("logcraft");
        sql(other, "CREATE TABLE t (i INT)");
        Path f = home.resolve("other").resolve("logcraft.mv.db");
        refused(zipOf("empty.zip", "logcraft.mv.db", Files.readAllBytes(f)), "기록이 들어 있지 않은");

        Path newer = home.resolve("newer").resolve("logcraft");
        migrate(newer, "logcraft", null);
        sql(newer, "INSERT INTO \"flyway_schema_history\" (\"installed_rank\", \"version\", \"description\", \"type\", \"script\", \"checksum\", \"installed_by\", \"execution_time\", \"success\") "
                + "VALUES (999, '999', 'future', 'SQL', 'V999__future.sql', 1, 'logcraft', 1, TRUE)");
        refused(zipOf("newer.zip", "logcraft.mv.db", Files.readAllBytes(home.resolve("newer").resolve("logcraft.mv.db"))), "더 새 버전");
    }

    // ------------------------------------------------------------ 바꾸다 실패

    void failedAndUntouched(DbRestore r) throws Exception {
        byte[] before = Files.readAllBytes(dbFile);
        r.prepare(zip);
        r.beforeOpen();
        assertThat(Files.readAllBytes(dbFile)).isEqualTo(before);
        assertThat(restore().lastResult().ok()).isFalse();
        assertThat(restore().pending()).as("켤 때마다 다시 실패하지 않게 예약을 지운다").isNull();
        assertNothingLeft();
        assertThat(title()).isEqualTo("지금 작업");
    }

    @Test
    void 먼저_백업하지_못하면_바꾸지_않는다() throws Exception {
        restore().prepare(zip);
        try (Stream<Path> s = Files.list(home.resolve("backup"))) {
            for (Path p : s.toList()) Files.delete(p);
        }
        Files.delete(home.resolve("backup"));
        Files.writeString(home.resolve("backup"), "폴더가 아닌 파일");
        byte[] before = Files.readAllBytes(dbFile);
        restore().beforeOpen();
        assertThat(Files.readAllBytes(dbFile)).isEqualTo(before);
        assertThat(restore().lastResult().ok()).isFalse();
        assertThat(restore().lastResult().message()).contains("먼저 백업하지 못했습니다");
        assertNothingLeft();
    }

    @ParameterizedTest
    @ValueSource(strings = {"before-move", "between-moves", "after-moves", "checked"})
    void 어느_단계에서_실패해도_원래_DB_로_돌아온다(String at) throws Exception {
        failedAndUntouched(new DbRestore(home, db, "logcraft") {
            @Override
            void step(String name) {
                if (name.equals(at)) throw new IllegalStateException("시험");
            }
        });
    }

    @Test
    void 바꾼_DB_가_열리지_않으면_원래_DB_로_돌아온다() throws Exception {
        failedAndUntouched(new DbRestore(home, db, "logcraft") {
            @Override
            void check(Path base) {
                super.check(base);
                if (base.equals(db)) throw new IllegalArgumentException("열 수 없습니다");
            }
        });
    }

    @Test
    void 원래_DB_를_제자리에_두지_못하면_빈_DB_로_켜지_않고_멈춘다() throws Exception {
        byte[] before = Files.readAllBytes(dbFile);
        restore().prepare(zip);
        DbRestore stuck = new DbRestore(home, db, "logcraft") {
            @Override
            void move(Path from, Path to) throws IOException {
                if (!from.equals(dbFile)) throw new IOException("시험");
                super.move(from, to);
            }
        };
        assertThatThrownBy(stuck::beforeOpen).isInstanceOf(IllegalStateException.class).hasMessageContaining("시작을 멈췄습니다");
        assertThat(dbFile).doesNotExist();

        restore().beforeOpen();   // 다시 켜면 돌아온다
        assertThat(Files.readAllBytes(dbFile)).isEqualTo(before);
        assertNothingLeft();
    }

    // ------------------------------------------------------------ 도중에 꺼짐

    @ParameterizedTest
    @ValueSource(strings = {"before-move", "between-moves", "after-moves", "checked"})
    void 어느_단계에서_꺼져도_다시_켜면_원래_DB_다(String at) throws Exception {
        byte[] before = Files.readAllBytes(dbFile);
        restore().prepare(zip);
        assertThatThrownBy(() -> offAt(at).beforeOpen()).isInstanceOf(PowerOff.class);
        restore().beforeOpen();
        assertThat(Files.readAllBytes(dbFile)).isEqualTo(before);
        assertThat(restore().lastResult().message()).contains("도중에");
        assertNothingLeft();
    }

    /** 되돌릴 원래 DB 가 남은 채로 켜면, 그때 쓴 글이 다음에 켤 때 원래 DB 로 덮인다 */
    @ParameterizedTest
    @ValueSource(strings = {"lock", "state"})
    void 바꾸다_꺼진_뒤_복원_파일을_열지_못하면_켜지_않고_멈춘다(String broken) throws Exception {
        byte[] before = Files.readAllBytes(dbFile);
        restore().prepare(zip);
        assertThatThrownBy(() -> offAt("after-moves").beforeOpen()).isInstanceOf(PowerOff.class);
        Path f = home.resolve("restore").resolve(broken), aside = home.resolve("aside");
        Files.move(f, aside);
        Files.createDirectory(f);   // 파일로 열 수 없다

        assertThatThrownBy(() -> restore().beforeOpen()).isInstanceOf(IllegalStateException.class).hasMessageContaining("시작을 멈췄습니다");

        Files.delete(f);
        Files.move(aside, f);
        restore().beforeOpen();
        assertThat(Files.readAllBytes(dbFile)).isEqualTo(before);
        assertNothingLeft();
    }

    @Test
    void 예약만_있을_때는_복원_파일을_열지_못해도_지금_DB_로_켠다() throws Exception {
        restore().prepare(zip);
        Files.createDirectory(home.resolve("restore").resolve("lock"));
        restore().beforeOpen();
        assertThat(title()).isEqualTo("지금 작업");
    }

    @Test
    void 같은_시각의_백업이_있으면_덮어쓰지_않고_다른_이름으로_남긴다() throws Exception {
        List<String> taken = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            String name = "logcraft-" + java.time.LocalDateTime.now().plusSeconds(i).format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + "-before-restore.zip";
            Files.writeString(home.resolve("backup").resolve(name), "먼저 있던 것");
            taken.add(name);
        }
        restore().prepare(zip);
        restore().beforeOpen();
        assertThat(restore().lastResult().message()).isEmpty();
        assertThat(restore().lastResult().ok()).isTrue();
        assertThat(taken).doesNotContain(restore().lastResult().backup());
        restore().prepare(home.resolve("backup").resolve(restore().lastResult().backup()));
        restore().beforeOpen();
        assertThat(title()).isEqualTo("지금 작업");
    }

    /** PC 시계를 뒤로 돌리면 전에 만든 백업의 시각이 지금보다 늦다 */
    @Test
    void 더_늦은_시각의_백업이_있어도_방금_만든_백업은_지우지_않는다() throws Exception {
        for (int i = 1; i <= 4; i++) {
            Path f = Files.writeString(home.resolve("backup").resolve("logcraft-2099010" + i + "-090000-before-restore.zip"), "x");
            Files.setLastModifiedTime(f, FileTime.from(Instant.now().plus(Duration.ofDays(1000 + i))));
        }
        restore().prepare(zip);
        restore().beforeOpen();
        Path made = home.resolve("backup").resolve(restore().lastResult().backup());
        assertThat(safetyCopies()).hasSize(3).contains(made);
        restore().prepare(made);
        restore().beforeOpen();
        assertThat(title()).isEqualTo("지금 작업");
    }

    @Test
    void 되돌리고_나면_되돌리기_전_백업을_최근_3개만_남긴다() throws Exception {
        for (int i = 1; i <= 4; i++) {
            Path f = Files.writeString(home.resolve("backup").resolve("logcraft-2026110" + i + "-090000-before-restore.zip"), "x");
            Files.setLastModifiedTime(f, FileTime.fromMillis(2_000_000L + i * 1000));
        }
        Path stubborn = Files.createDirectory(home.resolve("backup").resolve("logcraft-20261001-090000-before-restore.zip"));
        Files.writeString(stubborn.resolve("x"), "지워지지 않는 것");
        Files.setLastModifiedTime(stubborn, FileTime.fromMillis(1_000_000L));
        restore().prepare(zip);
        restore().beforeOpen();
        assertThat(restore().lastResult().ok()).as("정리하지 못해도 되돌리기는 끝난다").isTrue();
        assertThat(title()).isEqualTo("백업 때 작업");
        assertThat(safetyCopies()).extracting(p -> p.getFileName().toString()).containsExactlyInAnyOrder(restore().lastResult().backup(),
                "logcraft-20261104-090000-before-restore.zip", "logcraft-20261103-090000-before-restore.zip", stubborn.getFileName().toString());
        assertThat(zip).exists();
    }

    @Test
    void 끝난_뒤_정리하다_꺼졌으면_되돌린_DB_를_그대로_쓴다() throws Exception {
        byte[] old = Files.readAllBytes(dbFile);
        restore().prepare(zip);
        restore().beforeOpen();
        sql(db, "UPDATE work_item SET title = '되돌린 뒤에 쓴 것'");
        Files.write(home.resolve("restore").resolve("previous.mv.db"), old);
        Files.writeString(home.resolve("restore").resolve("state"), "phase=DONE\n");
        restore().beforeOpen();
        assertThat(title()).isEqualTo("되돌린 뒤에 쓴 것");
        assertNothingLeft();
    }

    // ------------------------------------------------------------ 다른 logCraft 가 쓰는 중

    /** 따로 띄운 프로그램이 DB 를 연 채로 있는다 */
    public static class Holder {
        public static void main(String[] a) throws Exception {
            try (Connection c = DriverManager.getConnection(url(Path.of(a[0])), "logcraft", "logcraft")) {
                System.out.println("open");
                while (System.in.read() >= 0) Thread.onSpinWait();
            }
        }
    }

    /** 백업한 뒤 옮기기 전에 누가 열어 쓰면, 그 글은 백업에도 되돌린 DB 에도 없다 */
    @Test
    void 백업부터_옮길_때까지_다른_프로그램이_DB_를_열_수_없다() throws Exception {
        List<String> opened = new ArrayList<>();
        restore().prepare(zip);
        new DbRestore(home, db, "logcraft") {
            @Override
            void step(String name) {
                if (!name.equals("before-move")) return;
                try {
                    sql(db, "UPDATE work_item SET title = '틈에 쓴 것'");
                    opened.add(name);
                } catch (SQLException expected) {
                    // 잠겨 있다
                }
            }
        }.beforeOpen();
        assertThat(opened).isEmpty();
        assertThat(restore().lastResult().ok()).isTrue();
        assertThat(title()).isEqualTo("백업 때 작업");
    }

    @Test
    void 다른_프로그램이_DB_를_쓰고_있으면_바꾸지_않고_예약을_남긴다() throws Exception {
        restore().prepare(zip);
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")), Holder.class.getName(), db.toString())
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            assertThat(p.inputReader().readLine()).isEqualTo("open");
            assertThat(DbRestore.inUse(dbFile)).isTrue();
            restore().beforeOpen();
            assertThat(restore().pending()).isNotNull();
            assertThat(safetyCopies()).isEmpty();
        } finally {
            p.getOutputStream().close();
            if (!p.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly().waitFor();
        }
        restore().beforeOpen();
        assertThat(title()).isEqualTo("백업 때 작업");
    }
}