package dev.logcraft.config;

import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;

import java.io.IOException;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 이미 켜져 있는데 또 실행하면(자동 시작한 뒤 run.bat 을 다시 누르는 것이 보통이다) '포트를 쓸 수 없음' 오류로 끝내지 않고,
 * 켜져 있는 쪽에 화면을 열어 달라고 한 뒤 조용히 끝난다.
 */
public final class AlreadyRunning implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {

    /** run.bat 이 이 값이면 창을 바로 닫는다 */
    static final int EXIT_OPENED = 10;
    /** 표준 출력을 UTF-8 로 (닫지 않는다: 닫으면 표준 출력 자체가 닫힌다) */
    private static final PrintStream CONSOLE_UTF8 = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
    private static final Pattern URL = Pattern.compile("\"url\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern VERSION = Pattern.compile("\"version\"\\s*:\\s*\"([^\"]*)\"");

    @Override
    public void onApplicationEvent(ApplicationEnvironmentPreparedEvent e) {
        exitIfRunning(e.getEnvironment().getProperty("server.port", Integer.class, 0), AppHome.home());
    }

    public static void exitIfRunning(int port, Path home) {
        String message = check(port, home, version());
        if (message == null) return;
        CONSOLE_UTF8.println("\n" + message + "\n");
        System.exit(message.startsWith(OLD) ? 1 : System.getProperty("os.name", "").toLowerCase().contains("win") ? EXIT_OPENED : 0);
    }

    private static final String OLD = "[안내] 다른 버전";

    /** @return 켜져 있으면 알릴 말, 아니면 null (다른 프로그램이나 다른 사용자가 쓰는 포트도 null: 평소처럼 시작해 오류를 낸다) */
    static String check(int port, Path home, String mine) {
        if (port <= 0) return null;
        try {
            Path f = home.resolve(AccessToken.FILE);
            if (!Files.exists(f)) return null;
            String token = Files.readString(f, StandardCharsets.UTF_8).strip();
            HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).connectTimeout(Duration.ofSeconds(1)).build();
            HttpResponse<String> open = send(http, port, token, "/api/open", HttpRequest.BodyPublishers.noBody());
            String theirs = group(VERSION, open.body());
            if (open.statusCode() == 200 && mine.equals(theirs)) {
                return "logCraft 가 이미 켜져 있어 그 화면을 엽니다. 열리지 않으면 이 주소로 여세요 (한 번만 쓸 수 있음):\n  " + group(URL, open.body());
            }
            // /api/open 이 없는 1.13 이전 버전이거나, 업데이트했는데 예전 것이 아직 켜져 있음
            boolean logcraft = open.statusCode() == 200
                    || (open.statusCode() == 404 || open.statusCode() == 405) && send(http, port, token, "/api/status", null).body().contains("\"autoToday\"");
            return logcraft ? OLD + "(" + (theirs == null ? "1.13 이전" : theirs) + ")의 logCraft 가 켜져 있습니다. 그 실행 창을 닫고 다시 실행하세요" : null;
        } catch (IOException e) {
            return null;   // 아무도 듣고 있지 않다
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private static HttpResponse<String> send(HttpClient http, int port, String token, String path, HttpRequest.BodyPublisher post)
            throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(3)).header(AccessToken.HEADER, token);
        return http.send(post == null ? b.build() : b.POST(post).build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String group(Pattern p, String s) {
        Matcher m = p.matcher(s);
        return m.find() ? m.group(1) : null;
    }

    public static String version() {
        String v = AlreadyRunning.class.getPackage().getImplementationVersion();
        return v == null ? "dev" : v;
    }
}
