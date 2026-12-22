package dev.logcraft.demo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * --demo 로 실행했을 때의 준비. 실제 기록과 섞이지 않게 별도 폴더(~/.logcraft-demo)와 포트(18081)를 쓰고,
 * 실행할 때마다 처음 상태에서 시작한다.
 */
public final class DemoMode {

    static final String MARKER = ".logcraft-demo";

    private DemoMode() {}

    public static boolean requested(String[] args) {
        for (String a : args) if ("--demo".equals(a)) return true;
        return false;
    }

    public static Path home() {
        String set = System.getProperty("logcraft.home");
        return set != null && !set.isBlank() ? Path.of(set) : Path.of(System.getProperty("user.home"), ".logcraft-demo");
    }

    /** 데모가 쓸 포트: --server.port, -Dserver.port, 기본 18081 */
    public static int port(String[] args) {
        String v = System.getProperty("server.port", "18081");
        for (String a : args) if (a.startsWith("--server.port=")) v = a.substring("--server.port=".length());
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public static Path prepare() throws IOException {
        Path home = home();
        reset(home);
        System.setProperty("logcraft.home", home.toString());
        System.setProperty("app.demo", "true");
        if (System.getProperty("server.port") == null) System.setProperty("server.port", "18081");
        return home;
    }

    /** 데모 폴더(표시 파일이 있는 폴더)만 지우고 다시 만든다. 다른 폴더는 절대 지우지 않는다 */
    static void reset(Path home) throws IOException {
        if (Files.exists(home)) {
            if (!Files.exists(home.resolve(MARKER))) {
                throw new IllegalStateException(home + " 는 데모 폴더가 아니라서 비우지 않습니다. 다른 폴더를 지정하세요");
            }
            try (Stream<Path> all = Files.walk(home)) {
                for (Path p : all.sorted(Comparator.reverseOrder()).toList()) {
                    p.toFile().setWritable(true); // git 객체 파일은 읽기 전용일 수 있다 (Windows)
                    Files.delete(p);
                }
            }
        }
        Files.createDirectories(home);
        Files.writeString(home.resolve(MARKER), "logCraft 데모 데이터 폴더입니다. --demo 로 실행할 때마다 비우고 다시 만듭니다.\n");
    }
}
