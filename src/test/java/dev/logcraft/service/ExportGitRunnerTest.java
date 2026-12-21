package dev.logcraft.service;

import dev.logcraft.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 내보내기의 git 실행: 사람에게 묻는 상황에서 멈추지 않는지, 오류를 제대로 전하는지.
 * 실제 git 으로 임시 저장소를 만들어 확인한다.
 */
class ExportGitRunnerTest {

    /** git() 만 쓰므로 다른 의존성 없이 만든다 */
    private static ExportService runner() {
        return new ExportService(null, null, null, null, null, null, null, null, null,
                new AppProperties(null, null, null, null, null, null), null, null);
    }

    private static void sh(Path dir, String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        assertEquals(0, p.waitFor(), String.join(" ", cmd) + "\n" + out);
    }

    private static boolean gitAvailable() {
        try {
            return new ProcessBuilder("git", "--version").start().waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static Path repoWithCommit(Path base) throws Exception {
        Path repo = Files.createDirectories(base.resolve("work"));
        sh(repo, "git", "init", "-q", "-b", "main");
        sh(repo, "git", "config", "user.name", "t");
        sh(repo, "git", "config", "user.email", "t@example.com");
        Files.writeString(repo.resolve("a.md"), "x");
        sh(repo, "git", "add", ".");
        sh(repo, "git", "commit", "-q", "-m", "init");
        return repo;
    }

    @Test
    void returnsStdoutOnlySoWarningsDoNotBreakParsing(@TempDir Path tmp) throws Exception {
        assumeTrue(gitAvailable());
        Path repo = repoWithCommit(tmp);
        String n = runner().git(repo, "rev-list", "--count", "HEAD").trim();
        assertEquals("1", n);
    }

    @Test
    void failureCarriesGitsOwnMessage(@TempDir Path tmp) throws Exception {
        assumeTrue(gitAvailable());
        Path repo = repoWithCommit(tmp);
        IOException e = assertThrows(IOException.class, () -> runner().git(repo, "rev-parse", "no-such-ref"));
        assertTrue(e.getMessage().contains("rev-parse"), e.getMessage());
        assertTrue(e.getMessage().toLowerCase().contains("unknown revision") || e.getMessage().contains("ambiguous"), e.getMessage());
    }

    /**
     * 예전에는 git 이 무언가를 기다리면(로그인 창, 호스트 키 확인) 시간 제한이 듣지 않아 영원히 멈췄다.
     * 응답하지 않는 ssh 를 흉내 내 push 가 제한 시간에 끊기는지 본다.
     */
    @Test
    void hangingPushIsStoppedByTimeout(@TempDir Path tmp) throws Exception {
        assumeTrue(gitAvailable() && !System.getProperty("os.name").toLowerCase().contains("win"));
        Path repo = repoWithCommit(tmp);
        Path fakeSsh = tmp.resolve("hang-ssh.sh");
        Files.writeString(fakeSsh, "#!/bin/sh\nsleep 60\n");
        Files.setPosixFilePermissions(fakeSsh, PosixFilePermissions.fromString("rwx------"));
        sh(repo, "git", "config", "core.sshCommand", fakeSsh.toString());
        sh(repo, "git", "remote", "add", "origin", "ssh://git@example.invalid/x.git");

        ExportService s = runner();
        s.timeouts(3, 3);
        long t0 = System.nanoTime();
        IOException e = assertThrows(IOException.class, () -> s.git(repo, "push", "origin", "main"));
        long seconds = (System.nanoTime() - t0) / 1_000_000_000L;
        assertTrue(seconds < 20, "제한 시간 뒤에 끊겨야 한다: " + seconds + "초");
        assertTrue(e.getMessage().contains("끝나지 않아 멈췄습니다"), e.getMessage());
    }

    @Test
    void batchModeIsAddedWithoutReplacingDeployKeySettings() {
        assertEquals("ssh -o BatchMode=yes", ExportService.withBatchMode(""));
        assertEquals("ssh -i ~/.ssh/deploy -o IdentitiesOnly=yes -o BatchMode=yes",
                ExportService.withBatchMode("ssh -i ~/.ssh/deploy -o IdentitiesOnly=yes"));
        assertEquals("\"C:/Program Files/Git/usr/bin/ssh.exe\" -i k -o BatchMode=yes",
                ExportService.withBatchMode("\"C:/Program Files/Git/usr/bin/ssh.exe\" -i k"));
        assertEquals("ssh -o BatchMode=no", ExportService.withBatchMode("ssh -o BatchMode=no"));
        assertNull(ExportService.withBatchMode("plink -batch"), "ssh 가 아닌 명령은 건드리지 않는다");
    }

    @Test
    void networkCommandsAreKnown() {
        assertTrue(ExportService.NETWORK_COMMANDS.containsAll(List.of("push", "pull", "fetch")));
        assertEquals("0", ExportService.GIT_ENV.get("GIT_TERMINAL_PROMPT"));
        assertEquals("never", ExportService.GIT_ENV.get("GCM_INTERACTIVE"));
    }
}
