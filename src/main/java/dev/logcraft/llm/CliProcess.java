package dev.logcraft.llm;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 외부 명령(claude, codex, git 등)을 실행하는 공통 방법.
 * 출력은 따로 읽어 막히지 않게 하고, 시간 초과 때는 자식 프로세스까지 끈다 (Windows 의 cmd → node 처럼).
 */
public final class CliProcess {

    public static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase().contains("win");

    public record Result(int exit, String stdout, String stderr) {
        public boolean ok() {
            return exit == 0;
        }
    }

    /** 실행 자체를 못 했을 때 (명령 없음 등) */
    public static class StartFailed extends IOException {
        public StartFailed(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** 시간 안에 끝나지 않았을 때 */
    public static class TimedOut extends IOException {
        public TimedOut(String message) {
            super(message);
        }
    }

    private CliProcess() {}

    public static Result run(List<String> cmd, Path workDir, String stdin, long timeoutSeconds) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        if (workDir != null) pb.directory(workDir.toFile());
        Process p;
        try {
            p = pb.start();
        } catch (IOException e) {
            throw new StartFailed("실행하지 못했습니다: " + String.join(" ", cmd.subList(0, Math.min(3, cmd.size()))), e);
        }
        CompletableFuture<byte[]> out = readAsync(p.getInputStream());
        CompletableFuture<byte[]> err = readAsync(p.getErrorStream());
        try (OutputStream os = p.getOutputStream()) {
            if (stdin != null) os.write(stdin.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            // 프로세스가 입력을 받기 전에 끝난 경우: 아래에서 종료 코드와 오류로 판단
        }
        try {
            if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                killTree(p);
                throw new TimedOut("응답 시간 초과 (" + timeoutSeconds + "초)");
            }
            return new Result(p.exitValue(),
                    new String(out.get(10, TimeUnit.SECONDS), StandardCharsets.UTF_8).trim(),
                    new String(err.get(10, TimeUnit.SECONDS), StandardCharsets.UTF_8).trim());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            killTree(p);
            throw new IOException("중단됨", e);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("출력 읽기 실패: " + e.getMessage(), e);
        }
    }

    /** 짧게 끝나는 확인용 명령 (--version, --help). 실패하면 null */
    public static String quiet(List<String> cmd, Path workDir, long timeoutSeconds) {
        try {
            Result r = run(cmd, workDir, null, timeoutSeconds);
            return (r.stdout() + "\n" + r.stderr()).trim();
        } catch (Exception e) {
            return null;
        }
    }

    /** Windows 에서 claude.cmd 처럼 cmd → node 로 실행된 것도 함께 끈다 */
    public static void killTree(Process p) {
        p.descendants().forEach(ProcessHandle::destroyForcibly);
        p.destroyForcibly();
    }

    /**
     * 실행 파일 찾기. Windows 에서는 PATH(where.exe)와 흔한 설치 위치를 보고, .cmd/.bat 이면 cmd /c 로 감싼다
     * (npm 으로 설치하면 .cmd 라서 Java 가 이름만으로는 실행하지 못한다). 못 찾으면 이름 그대로.
     */
    public static List<String> locate(String name, List<String> extraCandidates) {
        if (!WINDOWS) {
            for (String c : extraCandidates) if (Files.isRegularFile(Path.of(c))) return List.of(c);
            return List.of(name);
        }
        List<String> candidates = new ArrayList<>();
        String where = quiet(List.of("where.exe", name), null, 10);
        if (where != null) {
            for (String line : where.split("\\R")) {
                String t = line.trim();
                if (!t.isEmpty() && Files.isRegularFile(Path.of(t))) candidates.add(t);
            }
        }
        candidates.addAll(extraCandidates);
        String exe = null, cmd = null;
        for (String c : candidates) {
            if (!Files.isRegularFile(Path.of(c))) continue;
            String lower = c.toLowerCase();
            if (exe == null && lower.endsWith(".exe")) exe = c;
            if (cmd == null && (lower.endsWith(".cmd") || lower.endsWith(".bat"))) cmd = c;
        }
        if (exe != null) return List.of(exe);
        if (cmd != null) return List.of("cmd", "/c", cmd);
        return List.of(name);
    }

    /** 사용자가 적은 경로를 실행 명령으로 (.cmd/.bat 은 cmd /c 로 감싼다) */
    public static List<String> commandFor(String path) {
        String lower = path.toLowerCase();
        return WINDOWS && (lower.endsWith(".cmd") || lower.endsWith(".bat")) ? List.of("cmd", "/c", path) : List.of(path);
    }

    /** 실제로 찾은 파일인지 (이름만 돌려받은 경우는 false) */
    public static boolean found(List<String> cmd) {
        String last = cmd.get(cmd.size() - 1);
        return Files.isRegularFile(Path.of(last)) || quiet(append(cmd, "--version"), null, 15) != null;
    }

    public static List<String> append(List<String> base, String... args) {
        List<String> l = new ArrayList<>(base);
        l.addAll(List.of(args));
        return l;
    }

    private static CompletableFuture<byte[]> readAsync(InputStream in) {
        return CompletableFuture.supplyAsync(() -> {
            try (in; ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                in.transferTo(bos);
                return bos.toByteArray();
            } catch (IOException e) {
                return new byte[0];
            }
        });
    }
}
