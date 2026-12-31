package dev.logcraft.llm;

import dev.logcraft.config.RuntimeConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CliProcessTest {

    /**
     * Windows 에서 codex 가 설치되지 않았을 때 where.exe 의 안내문("정보: ...")을 경로로 읽으려다
     * InvalidPathException 으로 설정 화면이 500 이 되던 문제. 경로로 읽을 수 없는 줄은 건너뛰어야 한다.
     */
    @Test
    void pathLinesSkipsMessagesThatAreNotPaths() {
        String nul = "bad\u0000path"; // 어느 OS 에서나 InvalidPathException 이 나는 문자열
        List<String> lines = CliProcess.pathLines("정보: 제공된 패턴에 해당되는 파일을 찾지 못했습니다.\n" + nul + "\n\n  C:\\tools\\codex.cmd  ");
        assertFalse(lines.contains(nul));
        assertTrue(lines.contains("C:\\tools\\codex.cmd"));
    }

    @Test
    void toPathNeverThrows() {
        assertNull(CliProcess.toPath(null));
        assertNull(CliProcess.toPath("  "));
        assertNull(CliProcess.toPath("a\u0000b"));
        assertFalse(CliProcess.isFile("a\u0000b"));
        assertFalse(CliProcess.isFile(null));
    }

    @Test
    void locateFallsBackToNameWhenNothingIsUsable(@TempDir Path dir) throws Exception {
        List<String> r = CliProcess.locate("no-such-tool-xyz", List.of("a\u0000b", dir.resolve("missing").toString()));
        assertEquals(List.of("no-such-tool-xyz"), r);

        if (!CliProcess.WINDOWS) {
            Path real = Files.createFile(dir.resolve("tool"));
            assertEquals(List.of(real.toString()), CliProcess.locate("tool", List.of("a\u0000b", real.toString())));
        }
    }

    @Test
    void invalidToolPathIsAFriendlyInputError() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> RuntimeConfig.validateToolPath("co\u0000dex", "codex"));
        assertTrue(e.getMessage().contains("경로 형식"));
    }

    /** 받는 쪽이 입력을 읽지 않으면 큰 입력은 파이프가 차서 막힌다. 그동안에도 시간 제한은 걸려야 한다 */
    @Test
    void timesOutEvenWhenTheInputIsNeverRead() {
        List<String> sleeper = CliProcess.WINDOWS ? List.of("ping", "-n", "30", "127.0.0.1") : List.of("sleep", "30");
        long t0 = System.nanoTime();
        assertThrows(CliProcess.TimedOut.class, () -> CliProcess.run(sleeper, null, "가".repeat(400_000), 2));
        assertTrue(System.nanoTime() - t0 < 15_000_000_000L, "시간 제한이 걸리지 않고 프로세스가 끝날 때까지 기다림");
    }

    @Test
    void passesLargeInputWhole() throws Exception {
        List<String> echo = CliProcess.WINDOWS ? List.of("findstr", "^") : List.of("cat");
        String input = "0123456789abcdef\n".repeat(20_000);
        CliProcess.Result r = CliProcess.run(echo, null, input, 60);
        assertTrue(r.ok(), r.stderr());
        assertEquals(input.trim(), r.stdout().replace("\r", ""));
    }
}
