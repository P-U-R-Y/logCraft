package dev.logcraft.git;

import dev.logcraft.support.PathUtil;
import dev.logcraft.config.AccessToken;
import dev.logcraft.config.AppProperties;
import org.eclipse.jgit.lib.Repository;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 저장소의 post-commit 훅에 "서버에 알림" 한 줄을 넣는다.
 * 기존 훅이 있으면 덮어쓰지 않고 표시된 블록만 추가·교체한다.
 */
@Component
public class HookInstaller {

    static final String BEGIN = "# >>> logcraft >>>";
    static final String END = "# <<< logcraft <<<";
    /** 예전 이름으로 넣은 블록도 다시 설치·제거할 때 지운다 */
    static final String LEGACY_BEGIN = "# >>> career-log-assistant >>>";
    static final String LEGACY_END = "# <<< career-log-assistant <<<";
    private final String serverUrl;
    private final Path tokenFile;

    public HookInstaller(AppProperties app, AccessToken token) {
        this.serverUrl = app.hook().serverUrl();
        this.tokenFile = token.file();
    }

    /**
     * 훅에 넣는 블록. 접근 토큰은 값을 적지 않고 커밋할 때마다 데이터 폴더의 파일에서 읽는다
     * (저장소 폴더에 토큰이 남지 않고, 토큰을 바꿔도 훅을 다시 설치할 필요가 없다)
     */
    public String block() {
        return BEGIN + "\n"
                + "# 커밋 후 logCraft에 알림 (서버가 꺼져 있어도 커밋에는 영향 없음). 접근 토큰은 데이터 폴더에서 읽는다\n"
                + "# 토큰은 명령줄에 넣지 않고 표준 입력으로 넘긴다 (명령줄은 같은 PC 의 다른 사용자도 볼 수 있다)\n"
                + "{ printf 'header = \"" + AccessToken.HEADER + ": %s\"\\n' \"$(cat \"" + shPath(tokenFile) + "\")\" |\n"
                + "  curl -s -m 2 -K - -X POST \"" + serverUrl + "/api/hooks/commit\" \\\n"
                + "    --data-urlencode \"path=$(git rev-parse --show-toplevel)\"; } >/dev/null 2>&1 &\n"
                + END + "\n";
    }

    /** sh 의 큰따옴표 안에 넣을 경로: Windows 의 \ 는 / 로 (git bash 가 C:/… 를 읽는다), 특수 문자는 escape */
    static String shPath(Path p) {
        String s = p.toAbsolutePath().toString().replace('\\', '/');
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '$' || c == '`' || c == '\\') b.append('\\');
            b.append(c);
        }
        return b.toString();
    }

    /** 설치된 블록이 지금 버전과 같은지 (토큰 헤더가 없는 예전 블록이면 false) */
    public boolean upToDate(String repoPath) throws IOException {
        Path hookFile = hookFile(repoPath);
        if (!Files.exists(hookFile)) return false;
        return Files.readString(hookFile, StandardCharsets.UTF_8).replace("\r\n", "\n").contains(block());
    }

    public record Result(Path hookFile, boolean usedHooksPath, String message) {}

    public Result install(String repoPath) throws IOException {
        Path hookFile = hookFile(repoPath);
        Path dir = PathUtil.parentOf(hookFile);
        boolean usedHooksPath = !dir.endsWith(Path.of(".git", "hooks"));
        Files.createDirectories(dir);
        String content;
        if (Files.exists(hookFile)) {
            String old = Files.readString(hookFile, StandardCharsets.UTF_8).replace("\r\n", "\n");
            content = removeBlock(old);
            if (!content.endsWith("\n")) content += "\n";
            content += block();
        } else {
            content = "#!/bin/sh\n" + block();
        }
        Files.writeString(hookFile, content, StandardCharsets.UTF_8);
        hookFile.toFile().setExecutable(true, false);
        String msg = "훅 설치 완료: " + hookFile;
        if (usedHooksPath) msg += " (이 저장소는 core.hooksPath 설정을 쓰고 있어 그 폴더에 넣었습니다)";
        return new Result(hookFile, usedHooksPath, msg);
    }

    public void uninstall(String repoPath) throws IOException {
        Path hookFile = hookFile(repoPath);
        if (!Files.exists(hookFile)) return;
        String rest = removeBlock(Files.readString(hookFile, StandardCharsets.UTF_8).replace("\r\n", "\n"));
        if (rest.strip().equals("#!/bin/sh") || rest.isBlank()) Files.delete(hookFile);
        else Files.writeString(hookFile, rest, StandardCharsets.UTF_8);
    }

    private Path hookFile(String repoPath) throws IOException {
        try (Repository repo = GitScanner.open(repoPath)) {
            String hooksPath = repo.getConfig().getString("core", null, "hooksPath");
            File dir;
            if (hooksPath == null || hooksPath.isBlank()) {
                dir = new File(repo.getDirectory(), "hooks");
            } else {
                String hp = hooksPath.startsWith("~") ? System.getProperty("user.home") + hooksPath.substring(1) : hooksPath;
                File f = new File(hp);
                dir = f.isAbsolute() ? f : new File(repo.getWorkTree(), hp);
            }
            return dir.toPath().resolve("post-commit");
        }
    }

    static String removeBlock(String text) {
        return removeBlock(removeBlock(text, BEGIN, END), LEGACY_BEGIN, LEGACY_END);
    }

    private static String removeBlock(String text, String begin, String end) {
        int b = text.indexOf(begin);
        int e = text.indexOf(end);
        if (b < 0 || e < b) return text;
        int after = e + end.length();
        if (after < text.length() && text.charAt(after) == '\n') after++;
        return text.substring(0, b) + text.substring(after);
    }
}
