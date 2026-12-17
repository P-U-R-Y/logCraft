package dev.careerlog.git;

import java.io.File;
import java.util.Locale;

/** Windows / Git Bash / IntelliJ 가 각기 다르게 주는 경로를 같은 모양으로 맞춘다. */
public final class PathNormalizer {

    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    private PathNormalizer() {}

    public static String normalize(String path) {
        if (path == null) return null;
        String p = path.trim().replace('\\', '/');
        // Git Bash 형식 /c/Users/... → c:/Users/...
        if (p.length() >= 3 && p.charAt(0) == '/' && Character.isLetter(p.charAt(1)) && p.charAt(2) == '/') {
            p = p.charAt(1) + ":" + p.substring(2);
        }
        try {
            p = new File(p).getCanonicalPath().replace('\\', '/');
        } catch (Exception ignore) {
            // 존재하지 않는 경로면 그대로 사용
        }
        while (p.length() > 1 && p.endsWith("/") && !p.endsWith(":/")) p = p.substring(0, p.length() - 1);
        return WINDOWS ? p.toLowerCase(Locale.ROOT) : p;
    }
}
