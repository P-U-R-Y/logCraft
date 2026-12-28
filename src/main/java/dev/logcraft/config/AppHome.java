package dev.logcraft.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

/**
 * 데이터 폴더(~/.logcraft)를 정하고, 스프링이 뜨기 전에 시스템 속성으로 넘긴다.
 * <ul>
 *   <li>logcraft.home  — 데이터 폴더 (DB, 백업, 내보내기 캐시)</li>
 *   <li>logcraft.db    — H2 파일 경로 (확장자 제외)</li>
 *   <li>logcraft.db-user / logcraft.db-password — DB 계정</li>
 * </ul>
 * 예전 이름(~/.career-log-assistant)으로 쓰던 데이터가 있으면 한 번 옮기고, 옮길 수 없으면(다른 프로그램이 열고 있는 등)
 * 그 폴더를 그대로 쓴다. 데이터를 잃거나 두 군데로 나뉘지 않게 하는 것이 목적이다.
 */
public final class AppHome {

    private static final Logger log = LoggerFactory.getLogger(AppHome.class);
    static final String LEGACY_DIR = ".career-log-assistant";
    static final String LEGACY_DB = "careerlog";
    static final String DB = "logcraft";

    public record Layout(Path home, Path dbBase, String user, String password, boolean migrated) {}

    private AppHome() {}

    /** 정한 값을 시스템 속성으로 넘긴다. 이미 -Dlogcraft.home 으로 정했으면 그대로 쓴다 */
    public static Layout init() {
        Layout l = resolve(Path.of(System.getProperty("user.home")), System.getProperty("logcraft.home"));
        report = DataFolderGuard.protect(l.home());
        token = AccessToken.load(l.home());   // 권한을 확인한 폴더 안에 만든다
        new DbRestore(l.home(), l.dbBase(), l.user()).beforeOpen(); // 예약한 백업이 있으면 DB 를 열기 전에 바꾼다
        h2 = H2VersionGuard.beforeOpen(l.home(), l.dbBase()); // 버전이 바뀌었으면 열기 전에 원본 복사
        System.setProperty("logcraft.home", l.home().toString());
        System.setProperty("logcraft.db", l.dbBase().toString().replace('\\', '/'));
        System.setProperty("logcraft.db-user", l.user());
        System.setProperty("logcraft.db-password", l.password());
        return l;
    }

    private static volatile DataFolderGuard.Report report;
    private static volatile H2VersionGuard.Result h2;
    private static volatile AccessToken token;

    /** 로컬 접근 토큰. init 전이면 지금 데이터 폴더에서 읽는다 */
    public static AccessToken accessToken() {
        AccessToken t = token;
        if (t == null) token = t = AccessToken.load(home());
        return t;
    }

    /** 이번 실행에서 DB 를 열기 전에 확인한 H2 버전 (init 전이면 null) */
    public static H2VersionGuard.Result h2Result() {
        return h2;
    }

    /** 이번 실행에서 데이터 폴더를 확인한 결과 (권한, 동기화 폴더). init 전에는 지금 확인한다 */
    public static DataFolderGuard.Report report() {
        DataFolderGuard.Report r = report;
        if (r == null) report = r = DataFolderGuard.protect(home());
        return r;
    }

    public static Path home() {
        String h = System.getProperty("logcraft.home");
        return h != null ? Path.of(h) : Path.of(System.getProperty("user.home"), "." + DB);
    }

    static Layout resolve(Path userHome, String override) {
        if (override != null && !override.isBlank()) {
            Path home = Path.of(override);
            return new Layout(home, home.resolve("db").resolve(DB), DB, DB, false);
        }
        Path home = userHome.resolve("." + DB);
        Path legacy = userHome.resolve(LEGACY_DIR);
        if (Files.exists(home) || !Files.isDirectory(legacy)) {
            return new Layout(home, home.resolve("db").resolve(DB), DB, DB, false);
        }
        // 예전 이름의 데이터만 있다: 폴더를 옮기고 DB 파일 이름과 계정을 새 이름으로
        try {
            Files.move(legacy, home);
        } catch (Exception e) {
            log.warn("예전 데이터 폴더 {} 를 {} 로 옮기지 못해 그대로 씁니다: {}", legacy, home, e.toString());
            return new Layout(legacy, legacy.resolve("db").resolve(LEGACY_DB), LEGACY_DB, LEGACY_DB, false);
        }
        Path db = home.resolve("db");
        try {
            for (String ext : new String[]{".mv.db", ".trace.db"}) {
                Path from = db.resolve(LEGACY_DB + ext);
                if (Files.exists(from)) Files.move(from, db.resolve(DB + ext));
            }
            if (Files.exists(db.resolve(DB + ".mv.db"))) addUser(db.resolve(DB));
            log.info("예전 데이터 폴더를 {} 로 옮겼습니다", home);
            return new Layout(home, db.resolve(DB), DB, DB, true);
        } catch (Exception e) {
            // 폴더는 옮겼지만 DB 이름·계정을 못 바꿈: 예전 이름 그대로 연다
            log.warn("DB 파일 이름을 바꾸지 못해 예전 이름으로 엽니다: {}", e.toString());
            Path base = Files.exists(db.resolve(LEGACY_DB + ".mv.db")) ? db.resolve(LEGACY_DB) : db.resolve(DB);
            return new Layout(home, base, LEGACY_DB, LEGACY_DB, true);
        }
    }

    /** 여기서도 DB 를 한 번 여닫으므로 application.yml 처럼 닫을 때의 압축을 끈다 */
    static String legacyUrl(Path dbBase) {
        return "jdbc:h2:file:" + dbBase.toString().replace('\\', '/') + ";DATABASE_TO_LOWER=TRUE;MAX_COMPACT_TIME=0";
    }

    /** 예전 계정으로 열어 새 계정을 만든다 (DB 파일 안에 계정이 저장되어 있기 때문) */
    private static void addUser(Path dbBase) throws Exception {
        try (Connection c = DriverManager.getConnection(legacyUrl(dbBase), LEGACY_DB, LEGACY_DB); Statement s = c.createStatement()) {
            s.execute("CREATE USER IF NOT EXISTS " + DB + " PASSWORD '" + DB + "' ADMIN");
        }
    }
}
