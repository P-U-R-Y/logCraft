package dev.logcraft.config;

import dev.logcraft.support.PathUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * H2 는 버전이 바뀌면 예전 DB 파일을 열지 못할 수 있다 (공식 업그레이드 방법은 예전 버전으로 SQL 을 뽑아 새 버전에 다시 넣는 것뿐).
 * 원본 DB 는 이 PC 에 하나뿐이므로, H2 버전이 바뀐 채로 처음 켜질 때는 DB 를 열기 전에 파일을 그대로 복사해 둔다.
 * <ul>
 *   <li>{@code db/h2-version.txt} — 이 DB 를 마지막으로 정상적으로 연 H2 버전. 프로그램이 다 켜진 뒤에 적는다</li>
 *   <li>버전이 다르면 {@code backup/h2-<예전>-to-<지금>/} 에 DB 파일 원본을 복사 (이미 있으면 다시 하지 않음)</li>
 *   <li>열지 못하면 {@link H2VersionFailureAnalyzer} 가 원인과 되돌리는 방법을 콘솔에 보여 준다</li>
 * </ul>
 * H2 버전은 pom 의 {@code h2.version} 으로 고정하고, Dependabot 도 올리지 않게 했다. 올릴 때는 {@link #EXPECTED} 를 함께 바꾼다.
 */
public final class H2VersionGuard {

    private static final Logger log = LoggerFactory.getLogger(H2VersionGuard.class);

    /** pom 의 h2.version. 다른 버전이 들어오면 테스트가 실패해 모르고 올라가지 않는다 */
    public static final String EXPECTED = "2.3.232";

    static final String MARKER = "h2-version.txt";

    /** 확인 결과. copiedTo 는 원본을 복사한 폴더 (복사하지 않았으면 null) */
    public record Result(String previous, String current, Path copiedTo) {
        public boolean changed() {
            return previous != null && !previous.equals(current);
        }
    }

    private H2VersionGuard() {}

    /** 지금 실행 중인 H2 버전. H2 는 실행할 때만 쓰는 의존성(runtime)이라 이름으로 읽는다 */
    public static String current() {
        try {
            return String.valueOf(Class.forName("org.h2.engine.Constants").getField("VERSION").get(null));
        } catch (ReflectiveOperationException | LinkageError e) {
            return "unknown";
        }
    }

    /** DB 를 열기 전에 부른다 */
    public static Result beforeOpen(Path home, Path dbBase) {
        return beforeOpen(home, dbBase, current());
    }

    static Result beforeOpen(Path home, Path dbBase, String current) {
        Path dbDir = PathUtil.parentOf(dbBase);
        Path dbFile = dbBase.resolveSibling(dbBase.getFileName() + ".mv.db");
        String previous = read(dbDir.resolve(MARKER));
        if (!Files.exists(dbFile)) return new Result(previous, current, null);   // 새 DB: 다 켜진 뒤 표시
        if (previous == null || previous.equals(current)) return new Result(previous, current, null);

        Path target = home.resolve("backup").resolve("h2-" + previous + "-to-" + current);
        try {
            if (!Files.exists(target.resolve(dbFile.getFileName()))) {
                Files.createDirectories(target);
                try (DirectoryStream<Path> files = Files.newDirectoryStream(dbDir, dbBase.getFileName() + ".*")) {
                    for (Path f : files) Files.copy(f, target.resolve(f.getFileName()), StandardCopyOption.COPY_ATTRIBUTES);
                }
                Files.writeString(target.resolve("README.txt"),
                        "H2 " + previous + " 로 만든 DB 원본입니다. H2 " + current + " 로 처음 열기 전에 복사했습니다.\n"
                                + "새 버전에서 열리지 않으면, H2 " + previous + " 를 쓰는 logCraft 버전으로 되돌려 실행하세요.\n",
                        StandardCharsets.UTF_8);
            }
            log.warn("H2 버전이 {} → {} 로 바뀌었습니다. DB 를 열기 전에 원본을 복사해 두었습니다: {}", previous, current, target);
            return new Result(previous, current, target);
        } catch (IOException e) {
            // 복사하지 못한 채 열면 되돌릴 방법이 없다: 여기서 멈춘다
            throw new IllegalStateException("H2 버전이 " + previous + " → " + current + " 로 바뀌었는데 DB 원본을 복사하지 못해 시작을 멈췄습니다 ("
                    + target + "): " + e.getMessage(), e);
        }
    }

    /** 프로그램이 다 켜진 뒤 (DB 를 정상적으로 열고 마이그레이션까지 끝난 뒤) 부른다 */
    public static void opened(Path dbBase) {
        Path marker = PathUtil.parentOf(dbBase).resolve(MARKER);
        try {
            if (!current().equals(read(marker))) Files.writeString(marker, current() + "\n", StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.warn("H2 버전 표시를 남기지 못했습니다 ({}): {}", marker, e.getMessage());
        }
    }

    /** 이 DB 를 마지막으로 연 H2 버전 (모르면 null) */
    public static String lastOpened(Path dbBase) {
        return read(PathUtil.parentOf(dbBase).resolve(MARKER));
    }

    private static String read(Path marker) {
        try {
            if (!Files.exists(marker)) return null;
            String v = Files.readString(marker, StandardCharsets.UTF_8).strip();
            return v.isEmpty() ? null : v;
        } catch (IOException e) {
            return null;
        }
    }
}
