package dev.logcraft.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

class AppHomeTest {

    @Test
    void freshInstallUsesNewFolder(@TempDir Path home) {
        AppHome.Layout l = AppHome.resolve(home, null);
        assertEquals(home.resolve(".logcraft"), l.home());
        assertEquals("logcraft", l.user());
        assertFalse(l.migrated());
    }

    @Test
    void legacyDataIsMovedAndStillOpens(@TempDir Path home) throws Exception {
        // 예전 이름으로 만든 DB 한 개
        Path legacyDb = Files.createDirectories(home.resolve(".career-log-assistant/db")).resolve("careerlog");
        String oldUrl = "jdbc:h2:file:" + legacyDb.toString().replace('\\', '/') + ";DATABASE_TO_LOWER=TRUE";
        try (Connection c = DriverManager.getConnection(oldUrl, "careerlog", "careerlog"); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE note(v VARCHAR(20))");
            s.execute("INSERT INTO note VALUES ('kept')");
        }
        Files.writeString(home.resolve(".career-log-assistant/export-cache.properties"), "x=1");

        AppHome.Layout l = AppHome.resolve(home, null);

        assertTrue(l.migrated());
        assertFalse(Files.exists(home.resolve(".career-log-assistant")));
        assertTrue(Files.exists(home.resolve(".logcraft/db/logcraft.mv.db")));
        assertTrue(Files.exists(home.resolve(".logcraft/export-cache.properties")));
        String newUrl = "jdbc:h2:file:" + l.dbBase().toString().replace('\\', '/') + ";DATABASE_TO_LOWER=TRUE";
        try (Connection c = DriverManager.getConnection(newUrl, l.user(), l.password());
             ResultSet r = c.createStatement().executeQuery("SELECT v FROM note")) {
            assertTrue(r.next());
            assertEquals("kept", r.getString(1));
        }
    }

    @Test
    void legacyDbIsOpenedWithoutCompactionOnClose(@TempDir Path home) throws Exception {
        try (Connection c = DriverManager.getConnection(AppHome.legacyUrl(home.resolve("careerlog")), "careerlog", "careerlog");
             ResultSet r = c.createStatement().executeQuery("SELECT setting_value FROM information_schema.settings WHERE setting_name = 'MAX_COMPACT_TIME'")) {
            assertTrue(r.next());
            assertEquals("0", r.getString(1));
        }
    }

    @Test
    void existingNewFolderWins(@TempDir Path home) throws Exception {
        Files.createDirectories(home.resolve(".logcraft"));
        Files.createDirectories(home.resolve(".career-log-assistant"));
        AppHome.Layout l = AppHome.resolve(home, null);
        assertEquals(home.resolve(".logcraft"), l.home());
        assertTrue(Files.exists(home.resolve(".career-log-assistant")), "예전 폴더는 건드리지 않음");
    }
}
