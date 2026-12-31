package dev.logcraft.llm;

import java.util.Map;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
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

    /** Windows 기본 명령(where.exe 등)이 쓰는 콘솔 인코딩. -Dfile.encoding=UTF-8 로 실행해도 바뀌지 않는다 */
    static final Charset NATIVE = nativeCharset();

    private static Charset nativeCharset() {
        try {
            String n = System.getProperty("native.encoding", System.getProperty("sun.jnu.encoding"));
            return n == null ? Charset.defaultCharset() : Charset.forName(n);
        } catch (Exception e) {
            return Charset.defaultCharset();
        }
    }

    /** claude·codex 처럼 UTF-8 로 출력하는 명령 */
    public static Result run(List<String> cmd, Path workDir, String stdin, long timeoutSeconds) throws IOException {
        return run(cmd, workDir, stdin, timeoutSeconds, StandardCharsets.UTF_8);
    }

    static Result run(List<String> cmd, Path workDir, String stdin, long timeoutSeconds, Charset outputCharset) throws IOException {
        return run(cmd, workDir, stdin, timeoutSeconds, outputCharset, Map.of());
    }

    /** @param env 이 실행에만 더하거나 바꿀 환경 변수 (나머지는 그대로 물려받는다) */
    public static Result run(List<String> cmd, Path workDir, String stdin, long timeoutSeconds, Charset outputCharset,
                             Map<String, String> env) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        if (workDir != null) pb.directory(workDir.toFile());
        if (env != null && !env.isEmpty()) pb.environment().putAll(env);
        Process p;
        try {
            p = pb.start();
        } catch (IOException e) {
            throw new StartFailed("실행하지 못했습니다: " + String.join(" ", cmd.subList(0, Math.min(3, cmd.size()))), e);
        }
        CompletableFuture<byte[]> out = readAsync(p.getInputStream());
        CompletableFuture<byte[]> err = readAsync(p.getErrorStream());
        writeAsync(p.getOutputStream(), stdin);
        try {
            if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                killTree(p);
                throw new TimedOut("응답 시간 초과 (" + timeoutSeconds + "초)");
            }
            return new Result(p.exitValue(),
                    new String(out.get(10, TimeUnit.SECONDS), outputCharset).trim(),
                    new String(err.get(10, TimeUnit.SECONDS), outputCharset).trim());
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

    /** Windows 기본 명령(icacls, whoami 등): 출력을 콘솔 인코딩으로 읽는다 */
    public static Result runNative(List<String> cmd, long timeoutSeconds) throws IOException {
        return run(cmd, null, null, timeoutSeconds, NATIVE);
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
            for (String c : extraCandidates) if (isFile(c)) return List.of(c);
            return List.of(name);
        }
        List<String> candidates = new ArrayList<>(whereLines(name));
        candidates.addAll(extraCandidates);
        String exe = null, cmd = null;
        for (String c : candidates) {
            if (!isFile(c)) continue;
            String lower = c.toLowerCase();
            if (exe == null && lower.endsWith(".exe")) exe = c;
            if (cmd == null && (lower.endsWith(".cmd") || lower.endsWith(".bat"))) cmd = c;
        }
        if (exe != null) return List.of(exe);
        if (cmd != null) return List.of("cmd", "/c", cmd);
        return List.of(name);
    }

    /**
     * where.exe 가 찾은 경로들. 못 찾으면 where.exe 는 종료 코드 1 과 함께 stderr 에 안내문
     * ("정보: 제공된 패턴에 해당되는 파일을 찾지 못했습니다.")을 쓰므로, 성공했을 때의 stdout 만 본다.
     * 출력은 콘솔 코드 페이지(한국어 Windows 는 CP949)라 그 인코딩으로 읽는다.
     */
    static List<String> whereLines(String name) {
        try {
            Result r = run(List.of("where.exe", name), null, null, 10, NATIVE);
            return r.ok() ? pathLines(r.stdout()) : List.of();
        } catch (Exception e) {
            return List.of();
        }
    }

    /** 여러 줄 출력에서 경로로 읽을 수 있는 줄만 (안내문·빈 줄은 건너뜀) */
    static List<String> pathLines(String output) {
        List<String> out = new ArrayList<>();
        if (output == null) return out;
        for (String line : output.split("\\R")) {
            String t = line.trim();
            if (!t.isEmpty() && toPath(t) != null) out.add(t);
        }
        return out;
    }

    /** 경로로 바꿀 수 없는 문자열(Windows 에서 ':' 나 '?' 가 엉뚱한 곳에 있는 등)이면 null. 예외를 던지지 않는다 */
    public static Path toPath(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return Path.of(s.trim());
        } catch (InvalidPathException e) {
            return null;
        }
    }

    public static boolean isFile(String s) {
        Path p = toPath(s);
        return p != null && Files.isRegularFile(p);
    }

    /** 사용자가 적은 경로를 실행 명령으로 (.cmd/.bat 은 cmd /c 로 감싼다) */
    public static List<String> commandFor(String path) {
        String lower = path.toLowerCase();
        return WINDOWS && (lower.endsWith(".cmd") || lower.endsWith(".bat")) ? List.of("cmd", "/c", path) : List.of(path);
    }

    /** 실제로 찾은 파일인지 (이름만 돌려받은 경우는 false) */
    public static boolean found(List<String> cmd) {
        String last = cmd.get(cmd.size() - 1);
        return isFile(last) || quiet(append(cmd, "--version"), null, 15) != null;
    }

    public static List<String> append(List<String> base, String... args) {
        List<String> l = new ArrayList<>(base);
        l.addAll(List.of(args));
        return l;
    }

    /**
     * 입출력 전용 스레드. 끝날 때까지 막혀 있는 일이라, 다른 일과 나눠 쓰는 공용 풀(코어 수만큼)에 맡기면
     * 여러 명령이 겹칠 때 시작조차 못 할 수 있다
     */
    private static final Executor IO = task -> {
        Thread t = new Thread(task, "cli-io");
        t.setDaemon(true);
        t.start();
    };

    /**
     * 입력을 따로 넘긴다. 받는 쪽이 읽지 않으면 큰 입력은 파이프가 차서 끝없이 막히는데,
     * 여기서 기다리면 시간 제한이 시작되지도 않는다. 프로세스가 끝나거나 꺼지면 풀린다
     */
    private static void writeAsync(OutputStream os, String stdin) {
        IO.execute(() -> {
            try (os) {
                if (stdin != null) os.write(stdin.getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                // 프로세스가 입력을 받기 전에 끝난 경우: 종료 코드와 오류로 판단한다
            }
        });
    }

    private static CompletableFuture<byte[]> readAsync(InputStream in) {
        return CompletableFuture.supplyAsync(() -> {
            try (in; ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                in.transferTo(bos);
                return bos.toByteArray();
            } catch (IOException e) {
                return new byte[0];
            }
        }, IO);
    }
}
