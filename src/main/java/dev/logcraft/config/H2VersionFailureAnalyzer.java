package dev.logcraft.config;

import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.core.Ordered;

import java.nio.file.Path;
import java.sql.SQLException;

/**
 * H2 가 DB 파일 형식 때문에 열지 못하고 시작이 실패하면, 긴 스택 대신 원인과 되돌리는 방법을 콘솔에 보여 준다.
 * (META-INF/spring.factories 로 등록)
 */
public class H2VersionFailureAnalyzer implements FailureAnalyzer, Ordered {

    /** H2 오류 코드: 지원하지 않는 DB 파일 버전 */
    static final int FILE_VERSION_ERROR = 90048;

    @Override
    public FailureAnalysis analyze(Throwable failure) {
        Throwable cause = find(failure);
        if (cause == null) return null;
        String db = System.getProperty("logcraft.db");
        Path dbBase = db == null ? null : Path.of(db);
        String last = dbBase == null ? null : H2VersionGuard.lastOpened(dbBase);
        String now = H2VersionGuard.current();
        String description = "DB 파일을 지금 H2 버전(" + now + ")으로 열 수 없습니다"
                + (last != null && !last.equals(now) ? ". 이 DB 는 H2 " + last + " 로 만들어졌습니다" : "")
                + (dbBase != null ? " (" + dbBase + ".mv.db)" : "") + ".\n원인: " + firstLine(cause.getMessage());
        String home = System.getProperty("logcraft.home");
        String copy = home != null && last != null && !last.equals(now)
                ? Path.of(home, "backup", "h2-" + last + "-to-" + now).toString()
                : "데이터 폴더의 backup/h2-<예전>-to-<지금>";
        String action = "데이터는 지워지지 않았습니다. 열기 전에 DB 원본을 복사해 두었습니다: " + copy + "\n"
                + "예전 버전으로 되돌려 실행하세요: logCraft 폴더에서 git checkout <예전 버전 태그> 후 run.bat (돌아오려면 git checkout main).";
        return new FailureAnalysis(description, action, cause);
    }

    /** 원인 사슬에서 H2 파일 형식 오류를 찾는다. 바깥 예외도 같은 문구를 품고 있어 가장 안쪽 것을 쓴다 */
    static Throwable find(Throwable t) {
        Throwable found = null;
        for (Throwable c = t; c != null; c = c.getCause() == c ? null : c.getCause()) {
            String m = c.getMessage();
            if ((c instanceof SQLException s && s.getErrorCode() == FILE_VERSION_ERROR)
                    || (m != null && m.contains("Unsupported database file version"))
                    || (m != null && c.getClass().getName().startsWith("org.h2.mvstore") && m.contains("format"))) {
                found = c;
            }
        }
        return found;
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        return s.lines().findFirst().orElse(s);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
