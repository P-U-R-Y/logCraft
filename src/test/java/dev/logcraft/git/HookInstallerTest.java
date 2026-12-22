package dev.logcraft.git;

import com.sun.net.httpserver.HttpServer;
import dev.logcraft.config.AccessToken;
import dev.logcraft.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class HookInstallerTest {

    static String git(Path dir, String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("git", "-C", dir.toString()));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) throw new IllegalStateException(String.join(" ", cmd) + "\n" + out);
        return out;
    }

    static HookInstaller installer(String url, Path home) {
        return new HookInstaller(new AppProperties(null, null, null, null, null, new AppProperties.Hook(url)), AccessToken.load(home));
    }

    @Test
    void 훅은_토큰_값을_적지_않고_커밋할_때_데이터_폴더에서_읽는다(@TempDir Path tmp) throws Exception {
        // sh 특수 문자가 든 경로 ($, `). 큰따옴표는 Windows 파일 이름에 쓸 수 없어 escape 규칙만 따로 본다
        Path home = Files.createDirectories(tmp.resolve("data $dir `q`"));
        HookInstaller h = installer("http://127.0.0.1:18080", home);
        String block = h.block();
        assertThat(block).contains("$(cat \"").contains("access-token")
                .doesNotContain(AccessToken.load(home).value())
                .contains("data \\$dir \\`q\\`");
        // 토큰이 curl 의 인자가 되면 다른 사용자가 프로세스 목록에서 읽을 수 있다
        assertThat(block.substring(block.indexOf("curl "))).contains("-K -").doesNotContain("$(cat").doesNotContain(AccessToken.HEADER);
    }

    @Test
    void 예전_훅은_새_버전으로_바꿔야_한다고_알아챈다(@TempDir Path tmp) throws Exception {
        Path repo = Files.createDirectories(tmp.resolve("repo"));
        git(repo, "init", "-q");
        HookInstaller h = installer("http://127.0.0.1:18080", tmp.resolve("home"));
        assertThat(h.upToDate(repo.toString())).isFalse();
        Path hook = repo.resolve(".git/hooks/post-commit");
        Files.writeString(hook, "#!/bin/sh\necho mine\n" + HookInstaller.BEGIN + "\ncurl -s -m 2 -X POST \"http://127.0.0.1:18080/api/hooks/commit\"\n"
                + HookInstaller.END + "\n");
        assertThat(h.upToDate(repo.toString())).isFalse();
        h.install(repo.toString());
        assertThat(h.upToDate(repo.toString())).isTrue();
        String content = Files.readString(hook);
        assertThat(content).startsWith("#!/bin/sh\necho mine\n").containsOnlyOnce(HookInstaller.BEGIN);
    }

    /** 실제로 커밋해서 훅이 토큰을 헤더로 보내는지 (git 이 훅을 sh 로 실행: Windows 는 Git for Windows 의 sh·curl) */
    @Test
    void 커밋하면_훅이_토큰과_경로를_보낸다(@TempDir Path tmp) throws Exception {
        BlockingQueue<String[]> got = new ArrayBlockingQueue<>(4);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/hooks/commit", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            got.add(new String[]{ex.getRequestHeaders().getFirst(AccessToken.HEADER), body});
            ex.sendResponseHeaders(202, -1);
            ex.close();
        });
        server.start();
        try {
            Path home = Files.createDirectories(tmp.resolve("home"));
            HookInstaller h = installer("http://127.0.0.1:" + server.getAddress().getPort(), home);
            Path repo = Files.createDirectories(tmp.resolve("repo"));
            git(repo, "init", "-q");
            git(repo, "config", "user.name", "t");
            git(repo, "config", "user.email", "t@example.invalid");
            h.install(repo.toString());
            // 실제 curl 앞에 끼어들어 받은 인자를 적어 둔다: 토큰이 명령줄에 없는지
            Path bin = Files.createDirectories(tmp.resolve("bin")), args = tmp.resolve("args.txt");
            Path hook = repo.resolve(".git/hooks/post-commit");
            Files.writeString(bin.resolve("spy.sh"), "printf '%s\\n' \"$@\" > \"" + HookInstaller.shPath(args) + "\"\nexec curl \"$@\"\n");
            Files.writeString(hook, Files.readString(hook).replace("  curl -s", "  sh \"" + HookInstaller.shPath(bin.resolve("spy.sh")) + "\" -s"));
            Files.writeString(repo.resolve("a.txt"), "a");
            git(repo, "add", "a.txt");
            git(repo, "commit", "-q", "-m", "a");

            String[] req = got.poll(15, TimeUnit.SECONDS);
            assertThat(req).as("훅 알림이 오지 않음").isNotNull();
            assertThat(req[0]).isEqualTo(AccessToken.load(home).value());
            assertThat(req[1]).startsWith("path=");
            assertThat(Files.readString(args)).contains("-K").doesNotContain(AccessToken.load(home).value());
        } finally {
            server.stop(0);
        }
    }
}
