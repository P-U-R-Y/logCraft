package dev.logcraft.config;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AlreadyRunningTest {

    @TempDir Path home;
    HttpServer server;
    final Map<String, String> pages = new HashMap<>();
    String token;

    @BeforeEach
    void setUp() throws Exception {
        token = AccessToken.load(home).value();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String body = pages.get(ex.getRequestURI().getPath());
            int code = !token.equals(ex.getRequestHeaders().getFirst(AccessToken.HEADER)) ? 401 : body == null ? 404 : 200;
            byte[] b = (body == null ? "{}" : body).getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(code, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    String check(String mine) {
        return AlreadyRunning.check(server.getAddress().getPort(), home, mine);
    }

    @Test
    void 같은_버전이_켜져_있으면_화면을_열어_달라고_한다() {
        pages.put("/api/open", "{\"opened\":true,\"url\":\"http://127.0.0.1:1/?token=once\",\"version\":\"1.14.0\"}");
        assertThat(check("1.14.0")).contains("이미 켜져 있어").contains("?token=once");
    }

    @Test
    void 업데이트했는데_예전_것이_켜져_있으면_닫으라고_알린다() {
        pages.put("/api/open", "{\"url\":\"u\",\"version\":\"1.14.0\"}");
        assertThat(check("1.15.0")).contains("다른 버전(1.14.0)").contains("닫고 다시");
        pages.clear();
        pages.put("/api/status", "{\"autoToday\":3}");   // /api/open 이 없던 버전
        assertThat(check("1.14.0")).contains("1.13 이전").contains("닫고 다시");
    }

    @Test
    void 다른_프로그램이나_빈_포트면_평소처럼_시작한다() {
        assertThat(check("1.14.0")).isNull();                                            // 404 만 주는 다른 서버
        assertThat(AlreadyRunning.check(server.getAddress().getPort(), home.resolve("none"), "1")).isNull();
        int port = server.getAddress().getPort();
        server.stop(0);
        assertThat(AlreadyRunning.check(port, home, "1")).isNull();
        assertThat(AlreadyRunning.check(0, home, "1")).isNull();
    }
}
