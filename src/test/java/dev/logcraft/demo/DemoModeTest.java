package dev.logcraft.demo;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class DemoModeTest {

    @Test
    void resetClearsOnlyDemoFolders(@TempDir Path tmp) throws Exception {
        Path demo = tmp.resolve("demo");
        DemoMode.reset(demo);
        Files.writeString(demo.resolve("old.txt"), "이전 데모");
        DemoMode.reset(demo);
        assertFalse(Files.exists(demo.resolve("old.txt")), "다시 실행하면 처음 상태");
        assertTrue(Files.exists(demo.resolve(DemoMode.MARKER)));

        Path notDemo = Files.createDirectories(tmp.resolve("real"));
        Files.writeString(notDemo.resolve("keep.txt"), "실제 데이터");
        assertThrows(IllegalStateException.class, () -> DemoMode.reset(notDemo), "표시 파일이 없으면 지우지 않음");
        assertTrue(Files.exists(notDemo.resolve("keep.txt")));
    }
}
