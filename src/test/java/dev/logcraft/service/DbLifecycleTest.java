package dev.logcraft.service;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 원본 DB 가 하나뿐이라, 실제 사용자 DB 에 일어나는 두 가지를 끝까지 해 본다.
 * <ol>
 *   <li>예전 버전에서 쓰던 DB 에 새 마이그레이션이 적용돼도 데이터가 그대로인지</li>
 *   <li>설정 화면의 백업 zip 을 안내대로 풀면 같은 데이터로 다시 열리는지</li>
 * </ol>
 */
class DbLifecycleTest {

    /** 프로그램과 같은 연결 설정: application.yml 의 주소를 그대로 읽어 쓴다 */
    static DriverManagerDataSource ds(Path base) {
        var yml = new YamlPropertiesFactoryBean();
        yml.setResources(new ClassPathResource("application.yml"));
        String url = yml.getObject().getProperty("spring.datasource.url");
        assertThat(url).contains("${logcraft.db}");
        return new DriverManagerDataSource(url.replace("${logcraft.db}", base.toString().replace('\\', '/')), "logcraft", "logcraft");
    }

    /** 닫을 때의 압축이 켜져 있으면 H2 2.3.232 가 드물게 표를 잃는다. 드물어서 손실 대신 설정이 적용됐는지 본다 */
    @Test
    void 닫을_때_파일을_줄이지_않는다(@TempDir Path tmp) {
        JdbcTemplate jdbc = new JdbcTemplate(ds(tmp.resolve("db").resolve("logcraft")));
        assertThat(jdbc.queryForObject("SELECT setting_value FROM information_schema.settings WHERE setting_name = 'MAX_COMPACT_TIME'",
                String.class)).isEqualTo("0");
        close(jdbc);
    }

    static Flyway flyway(DriverManagerDataSource ds, String target) {
        var c = Flyway.configure().dataSource(ds).locations("classpath:db/migration");
        if (target != null) c = c.target(target);
        return c.load();
    }

    static void close(JdbcTemplate jdbc) {
        jdbc.execute("SHUTDOWN");
    }

    @Test
    void 예전_버전_DB_에_새_마이그레이션을_적용해도_데이터가_그대로다(@TempDir Path tmp) {
        DriverManagerDataSource ds = ds(tmp.resolve("db").resolve("logcraft"));
        Flyway all = flyway(ds, null);
        MigrationInfo[] known = all.info().all();
        assertThat(known.length).as("마이그레이션 파일").isGreaterThanOrEqualTo(2);
        String latest = known[known.length - 1].getVersion().getVersion();
        String previous = known[known.length - 2].getVersion().getVersion();

        // 1) 바로 전 버전까지만 만든 DB (= 지금 사용자 PC 에 있을 수 있는 DB) 에 데이터를 넣는다
        flyway(ds, previous).migrate();
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        seed(jdbc);
        Map<String, Integer> before = counts(jdbc);

        // 2) 새 버전으로 켤 때처럼 남은 마이그레이션을 적용한다
        all.migrate();
        assertThat(all.info().current().getVersion().getVersion()).isEqualTo(latest);
        assertThat(all.info().pending()).isEmpty();
        assertThat(counts(jdbc)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT title FROM work_item WHERE id = 1", String.class)).isEqualTo("주문 조회 성능 개선");
        assertThat(jdbc.queryForObject("SELECT message FROM commit_log WHERE hash = 'abc123'", String.class)).contains("인덱스");
        assertThat(jdbc.queryForObject("SELECT content_md FROM document WHERE id = 1", String.class)).isEqualTo("# 보고\n\n- 조회 2.1초 → 0.4초");
        close(jdbc);
    }

    @Test
    void 내보내고_있던_문서만_켜진_채로_올라온다(@TempDir Path tmp) {
        DriverManagerDataSource ds = ds(tmp.resolve("db").resolve("logcraft"));
        flyway(ds, "5").migrate();
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.update("INSERT INTO repository (id, name, local_path, export_name) VALUES (1, 'shop', '/w/shop', 'shop')");
        jdbc.update("INSERT INTO work_item (id, repository_id, title) VALUES (1, 1, '초안')");
        String doc = "INSERT INTO document (id, type, period_from, period_to, title, content_md, lang, created_at) VALUES (?, 'EVAL', ?, ?, 't', 'x', ?, ?)";
        jdbc.update(doc, 1, null, null, "ko", "2026-12-01 10:00:00+09");   // 새 버전(2)에 밀려 나가지 않던 것
        jdbc.update(doc, 2, null, null, "ko", "2026-12-02 10:00:00+09");   // 나가고 있던 것
        jdbc.update(doc, 3, null, null, "en", "2026-12-02 10:00:00+09");
        jdbc.update(doc, 4, "2026-12-01", "2026-12-07", "ko", "2026-12-02 10:00:00+09");
        jdbc.update(doc, 5, null, null, "ko", "2026-12-09 10:00:00+09");   // 마지막 내보내기 뒤에 만든 것
        jdbc.update("INSERT INTO export_log (status, exported_at) VALUES ('PUSHED', '2026-12-05 23:00:00+09')");
        jdbc.update("INSERT INTO export_log (status, exported_at) VALUES ('FAILED', '2026-12-10 23:00:00+09')");

        flyway(ds, null).migrate();
        assertThat(jdbc.queryForList("SELECT id FROM document WHERE exportable ORDER BY id", Long.class)).containsExactly(2L, 3L, 4L);
        assertThat(jdbc.queryForObject("SELECT user_edited FROM work_item WHERE id = 1", Boolean.class)).isTrue();
        close(jdbc);
    }

    @Test
    void 놓쳤을_만한_커밋만_다시_분석한다(@TempDir Path tmp) {
        DriverManagerDataSource ds = ds(tmp.resolve("db").resolve("logcraft"));
        flyway(ds, "9").migrate();
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.update("INSERT INTO repository (id, name, local_path, export_name) VALUES (1, 'shop', '/w/shop', 'shop')");
        String c = "INSERT INTO commit_log (hash, repository_id, committed_at, message, files, summary_status, resume_value, error_message) VALUES (?, 1, DATEADD(MONTH, ?, CURRENT_TIMESTAMP), ?, ?, ?, ?, ?)";
        String jar = "[{\"path\":\"a.jar\"}]";
        jdbc.update(c, "jar", -1, "driver", jar, "SKIPPED", null, null);
        jdbc.update(c, "jar-old", -14, "driver", jar, "SKIPPED", null, null);
        jdbc.update(c, "empty", -1, "ci", "[]", "SKIPPED", null, null);
        jdbc.update(c, "by-date", -1, "x", jar, "SKIPPED", null, "건너뜀: 날짜 기준");
        jdbc.update(c, "cve", -1, "bump: cve-2026-1234", jar, "DONE", "대상 아님", null);
        jdbc.update(c, "typo", -1, "오타", jar, "DONE", "대상 아님", null);
        jdbc.update(c, "feature", -1, "CVE-2026-1234 대응", jar, "DONE", "상", null);

        flyway(ds, null).migrate();
        assertThat(jdbc.queryForList("SELECT hash FROM commit_log WHERE summary_status = 'PENDING' ORDER BY hash", String.class)).containsExactly("cve", "jar");
        close(jdbc);
    }

    @Test
    void 라이브러리를_바꾼_커밋은_다시_분석하지_않고_살린다(@TempDir Path tmp) {
        DriverManagerDataSource ds = ds(tmp.resolve("db").resolve("logcraft"));
        flyway(ds, "10").migrate();
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.update("INSERT INTO repository (id, name, local_path, export_name) VALUES (1, 'shop', '/w/shop', 'shop')");
        String c = "INSERT INTO commit_log (hash, repository_id, committed_at, message, files, summary, summary_status, resume_value) VALUES (?, 1, DATEADD(MONTH, ?, CURRENT_TIMESTAMP), 'm', ?, '요약', 'DONE', ?)";
        jdbc.update(c, "driver", -1, "[{\"path\":\"lib/Driver-42.7.15.JAR\",\"insertions\":0}]", "대상 아님");
        jdbc.update(c, "old", -14, "[{\"path\":\"lib/a.jar\"}]", "대상 아님");
        jdbc.update(c, "wrapper", -1, "[{\"path\":\"gradle/wrapper/gradle-wrapper.jar\"}]", "대상 아님");
        jdbc.update(c, "code", -1, "[{\"path\":\"a.jar.java\"}]", "대상 아님");
        jdbc.update(c, "top", -1, "[{\"path\":\"lib/a.jar\"}]", "상");

        flyway(ds, null).migrate();
        assertThat(jdbc.queryForList("SELECT hash || ':' || resume_value || ':' || summary_status FROM commit_log ORDER BY hash", String.class))
                .containsExactly("code:대상 아님:DONE", "driver:하:DONE", "old:대상 아님:DONE", "top:상:DONE", "wrapper:대상 아님:DONE");
        close(jdbc);
    }

    @Test
    void 한_번도_내보내지_않았으면_모두_꺼져_있다(@TempDir Path tmp) {
        DriverManagerDataSource ds = ds(tmp.resolve("db").resolve("logcraft"));
        flyway(ds, "5").migrate();
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.update("INSERT INTO document (type, title, content_md) VALUES ('EVAL', 't', 'x')");
        flyway(ds, null).migrate();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM document WHERE exportable", Integer.class)).isZero();
        close(jdbc);
    }

    @Test
    void 맨_처음_버전부터_순서대로_올려도_된다(@TempDir Path tmp) {
        DriverManagerDataSource ds = ds(tmp.resolve("db").resolve("logcraft"));
        Flyway all = flyway(ds, null);
        MigrationInfo[] known = all.info().all();
        flyway(ds, known[0].getVersion().getVersion()).migrate();
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.update("INSERT INTO repository (id, name, local_path, export_name) VALUES (1, 'shop', '/w/shop', 'shop-api')");
        for (MigrationInfo m : known) flyway(ds, m.getVersion().getVersion()).migrate();   // 한 단계씩
        assertThat(all.info().pending()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT export_name FROM repository WHERE id = 1", String.class)).isEqualTo("shop-api");
        close(jdbc);
    }

    @Test
    void 백업_zip_을_안내대로_풀면_같은_데이터로_열린다(@TempDir Path tmp) throws Exception {
        String saved = System.getProperty("logcraft.home");
        System.setProperty("logcraft.home", tmp.resolve("home").toString());
        try {
            Path base = tmp.resolve("home").resolve("db").resolve("logcraft");
            DriverManagerDataSource ds = ds(base);
            flyway(ds, null).migrate();
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            seed(jdbc);
            Map<String, Integer> before = counts(jdbc);

            BackupService backup = new BackupService(jdbc);
            BackupService.BackupFile f = backup.create();
            assertThat(backup.list()).extracting(BackupService.BackupFile::name).contains(f.name());
            assertThat(backup.resolve(f.name())).isPresent();
            assertThat(backup.resolve("../" + f.name())).isEmpty();   // 다운로드 이름 검사
            close(jdbc);

            // 설정 화면의 '복원하는 방법': 프로그램을 끄고, db 폴더 안 파일을 옮기고, zip 을 그 폴더에 푼다
            Path restored = tmp.resolve("restored").resolve("db");
            Files.createDirectories(restored);
            List<String> names = new ArrayList<>();
            try (InputStream in = Files.newInputStream(backup.resolve(f.name()).orElseThrow());
                 ZipInputStream zip = new ZipInputStream(in)) {
                for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                    Path out = restored.resolve(e.getName()).normalize();
                    assertThat(out.startsWith(restored)).isTrue();
                    Files.copy(zip, out);
                    names.add(e.getName());
                }
            }
            assertThat(names).contains("logcraft.mv.db");

            JdbcTemplate back = new JdbcTemplate(ds(restored.resolve("logcraft")));
            assertThat(counts(back)).isEqualTo(before);
            assertThat(back.queryForObject("SELECT content_md FROM document WHERE id = 1", String.class)).contains("0.4초");
            // 복원한 DB 로 그대로 켤 수 있다: 마이그레이션이 더 남아 있지 않다
            assertThat(flyway(ds(restored.resolve("logcraft")), null).info().pending()).isEmpty();
            close(back);
        } finally {
            if (saved == null) System.clearProperty("logcraft.home");
            else System.setProperty("logcraft.home", saved);
        }
    }

    @Test
    void 되돌리기_전_백업은_자동_백업에_밀려나지_않고_오늘_백업으로_치지_않는다(@TempDir Path tmp) throws Exception {
        String saved = System.getProperty("logcraft.home"), savedDb = System.getProperty("logcraft.db");
        System.setProperty("logcraft.home", tmp.toString());
        System.clearProperty("logcraft.db");
        try {
            DriverManagerDataSource ds = ds(tmp.resolve("db").resolve("logcraft"));
            flyway(ds, null).migrate();
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            BackupService backup = new BackupService(jdbc);
            Path dir = Files.createDirectories(backup.directory());
            for (int i = 0; i < 20; i++) {
                Path f = Files.writeString(dir.resolve("logcraft-20261101-0900%02d.zip".formatted(i)), "x");
                Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(2_000_000L + i * 1000));
            }
            String today = java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE);
            for (int i = 0; i < 5; i++) {
                Path f = Files.writeString(dir.resolve("logcraft-" + today + "-00000" + i + "-before-restore.zip"), "x");
                Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(1_000_000L + i * 1000));   // 가장 오래된 것
            }
            assertThat(backup.dailyIfMissing()).isTrue();
            assertThat(backup.list().stream().filter(b -> !b.beforeRestore())).hasSize(14).anyMatch(b -> b.name().contains(today));
            assertThat(backup.list().stream().filter(BackupService.BackupFile::beforeRestore)).extracting(BackupService.BackupFile::name)
                    .containsExactly("logcraft-" + today + "-000004-before-restore.zip", "logcraft-" + today + "-000003-before-restore.zip",
                            "logcraft-" + today + "-000002-before-restore.zip");

            // 시계를 뒤로 돌려 전에 만든 백업이 지금보다 늦은 시각이어도, 방금 만든 것과 지금 시각의 것을 남긴다
            Path mine = Files.writeString(dir.resolve("logcraft-" + today + "-000009-before-restore.zip"), "x");
            for (int i = 0; i < 20; i++) {
                for (String end : List.of(".zip", "-before-restore.zip")) {
                    Path f = Files.writeString(dir.resolve("logcraft-20990101-0900%02d".formatted(i) + end), "x");
                    Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.from(java.time.Instant.now().plus(java.time.Duration.ofDays(1000 + i))));
                }
            }
            Thread.sleep(1100);   // 이름이 초 단위다
            BackupService.BackupFile made = backup.create();
            assertThat(backup.list()).extracting(BackupService.BackupFile::name).contains(made.name(), mine.getFileName().toString());
            assertThat(backup.list().stream().filter(b -> !b.beforeRestore())).hasSize(14);
            assertThat(backup.list().stream().filter(BackupService.BackupFile::beforeRestore)).hasSize(3);

            // 켜져 있는 채로 예약하고 취소할 수 있다
            String name = made.name();
            backup.reserveRestore(name);
            assertThat(backup.pendingRestore()).isEqualTo(name);
            backup.cancelRestore();
            assertThat(backup.pendingRestore()).isNull();
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> backup.reserveRestore("../" + name)).hasMessageContaining("찾을 수 없습니다");
            close(jdbc);
        } finally {
            if (saved == null) System.clearProperty("logcraft.home");
            else System.setProperty("logcraft.home", saved);
            if (savedDb != null) System.setProperty("logcraft.db", savedDb);
        }
    }

    /** 첫 버전부터 있던 열만 쓴다: 어느 버전의 스키마에도 들어간다 */
    static void seed(JdbcTemplate jdbc) {
        jdbc.update("INSERT INTO repository (id, name, local_path, project_name, client_name, export_name) "
                + "VALUES (1, 'shop', '/w/shop', '주문 시스템', 'ACME', 'shop-api')");
        jdbc.update("INSERT INTO author_identity (email) VALUES ('me@example.com')");
        jdbc.update("INSERT INTO work_item (id, repository_id, title, problem, solution, result, impact, status) "
                + "VALUES (1, 1, '주문 조회 성능 개선', '느림', '인덱스', '2.1초 → 0.4초', '상', 'CONFIRMED')");
        jdbc.update("INSERT INTO commit_log (hash, repository_id, committed_at, author_email, message, summary_status, work_item_id) "
                + "VALUES ('abc123', 1, CURRENT_TIMESTAMP, 'me@example.com', 'perf: 주문 목록 인덱스 추가', 'DONE', 1)");
        jdbc.update("INSERT INTO work_item_note (work_item_id, question, answer) VALUES (1, '전후 수치는?', '2.1초 → 0.4초')");
        jdbc.update("INSERT INTO document (id, type, target_role, title, content_md) VALUES (1, 'EVAL', '백엔드', '보고', ?)",
                "# 보고\n\n- 조회 2.1초 → 0.4초");
        jdbc.update("INSERT INTO document_source (document_id, work_item_id) VALUES (1, 1)");
        jdbc.update("INSERT INTO mask_rule (pattern, replacement) VALUES ('ACME', '고객사')");
        jdbc.update("INSERT INTO export_log (status, message) VALUES ('PUSHED', 'ok')");
    }

    static Map<String, Integer> counts(JdbcTemplate jdbc) {
        Map<String, Integer> m = new TreeMap<>();
        for (String t : List.of("repository", "author_identity", "work_item", "commit_log", "work_item_note",
                "document", "document_source", "mask_rule", "export_log")) {
            m.put(t, jdbc.queryForObject("SELECT COUNT(*) FROM " + t, Integer.class));
        }
        return m;
    }
}
