package dev.logcraft.support;

import java.nio.file.Path;

/** 경로 도우미 */
public final class PathUtil {

    private PathUtil() {}

    /** 상위 폴더. 드라이브 루트처럼 상위가 없으면 null 대신 이유가 있는 예외 (파일을 둘 수 없는 자리) */
    public static Path parentOf(Path p) {
        Path parent = p.toAbsolutePath().getParent();
        if (parent == null) throw new IllegalArgumentException("상위 폴더가 없는 경로에는 파일을 둘 수 없습니다: " + p);
        return parent;
    }
}
