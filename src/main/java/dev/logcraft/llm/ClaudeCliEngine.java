package dev.logcraft.llm;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import dev.logcraft.config.AppProperties;
import dev.logcraft.config.RuntimeConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Claude Code CLI(claude -p)를 호출한다. Claude 구독 로그인을 그대로 쓰므로 API 키가 필요 없다.
 * 프롬프트는 stdin으로 넘기고, 빈 작업 폴더에서 실행해 어떤 저장소의 CLAUDE.md나 설정도 읽지 않게 한다.
 */
@Component
public class ClaudeCliEngine implements LlmEngine {

    private static final Logger log = LoggerFactory.getLogger(ClaudeCliEngine.class);
    private final AppProperties.ClaudeCli props;
    private final ObjectMapper om;
    private final Path workDir;

    private final RuntimeConfig cfg;

    public ClaudeCliEngine(AppProperties app, RuntimeConfig cfg, ObjectMapper om) throws IOException {
        this.props = app.llm().claudeCli();
        this.cfg = cfg;
        this.om = om;
        this.workDir = Files.createDirectories(Path.of(System.getProperty("java.io.tmpdir"), "logcraft-llm"));
    }

    @Override
    public String name() {
        return "claude-cli";
    }

    private String modelFor(LlmTask task) {
        if (task == LlmTask.COMMIT_ANALYSIS && notBlank(cfg.claudeCommitModel())) return cfg.claudeCommitModel();
        return notBlank(cfg.claudeModel()) ? cfg.claudeModel() : null;
    }

    @Override
    public String modelLabel(LlmTask task) {
        String m = modelFor(task);
        return "claude-cli" + (m == null ? "" : ":" + m);
    }

    @Override
    public String complete(LlmTask task, String system, String user) {
        List<String> cmd = new ArrayList<>(resolveCommand());
        cmd.add("-p");
        cmd.add("Follow the instructions given on stdin exactly. Do not use any tools. Reply with the answer only.");
        cmd.add("--output-format");
        cmd.add("json");
        String model = modelFor(task);
        if (model != null) {
            cmd.add("--model");
            cmd.add(model);
        }
        cmd.addAll(isolationFlags(resolveCommand()));
        String stdin = "# 지시\n" + system + "\n\n# 입력\n" + user + "\n";

        try {
            CliProcess.Result r = CliProcess.run(cmd, workDir, stdin, props.timeoutSeconds());
            return parse(r.stdout(), r.stderr(), r.exit());
        } catch (CliProcess.StartFailed e) {
            resolved = null; // 다음 호출 때 다시 찾는다
            throw new LlmUnavailableException("claude 명령을 실행하지 못했습니다 (" + String.join(" ", cmd.subList(0, Math.min(3, cmd.size())))
                    + "). 설정 화면에서 '다시 감지'를 누르거나 'claude 경로'를 적어 주세요", e);
        } catch (CliProcess.TimedOut e) {
            throw new LlmException("claude " + e.getMessage(), e);
        } catch (IOException e) {
            throw new LlmException("claude 실행 실패: " + e.getMessage(), e);
        }
    }

    private String parse(String stdout, String stderr, int exit) {
        // --output-format json: {"type":"result","is_error":false,"result":"...","usage":{...},"total_cost_usd":0.01, ...}
        int brace = stdout.indexOf('{');
        if (brace >= 0) {
            JsonNode node = null;
            try {
                node = om.readTree(stdout.substring(brace));
            } catch (tools.jackson.core.JacksonException ignore) {
                // JSON이 아니면 아래로
            }
            if (node != null) {
                captureUsage(node);
                String result = node.path("result").asString(null);
                if (node.path("is_error").asBoolean(false) || exit != 0) {
                    String msg = "claude 오류: " + (result != null ? result : stdout);
                    if (node.path("api_error_status").asInt(0) == 429 || looksLikeLimit(msg)) {
                        throw new LlmRateLimitException(msg);
                    }
                    if (looksLikeAuthProblem(msg)) {
                        throw new LlmUnavailableException(msg + " — PowerShell에서 claude 를 실행해 로그인하세요");
                    }
                    throw new LlmException(msg);
                }
                if (result != null) return result;
            }
        }
        if (exit != 0) {
            log.warn("claude exit={} stderr={}", exit, stderr);
            String msg = "claude 실패(exit " + exit + "): " + (stderr.isBlank() ? stdout : stderr);
            if (looksLikeLimit(msg)) throw new LlmRateLimitException(msg);
            throw new LlmException(msg);
        }
        return stdout;
    }

    private void captureUsage(JsonNode node) {
        JsonNode u = node.path("usage");
        String model = null;
        var names = node.path("modelUsage").propertyNames().iterator();
        if (names.hasNext()) model = names.next();
        Double cost = node.has("total_cost_usd") ? node.path("total_cost_usd").asDouble() : null;
        Long duration = node.has("duration_ms") ? node.path("duration_ms").asLong() : null;
        LlmUsageCapture.set(new LlmUsageCapture.Usage(model,
                u.path("input_tokens").asLong(0), u.path("output_tokens").asLong(0),
                u.path("cache_creation_input_tokens").asLong(0), u.path("cache_read_input_tokens").asLong(0),
                cost, duration));
    }

    static boolean looksLikeLimit(String msg) {
        String m = msg.toLowerCase();
        return m.contains("limit reached") || m.contains("hit your") || m.contains("usage limit")
                || m.contains("rate limit") || m.contains("rate_limit") || m.contains("weekly limit")
                || m.contains("session limit");
    }

    private volatile List<String> resolved;

    // ------------------------------------------------------------------ 실행 격리
    private volatile List<String> isolation;
    private volatile List<String> isolationFor;

    /**
     * 분석할 커밋 diff 는 남이 쓴 글일 수도 있다. 그 안의 지시(프롬프트 인젝션)가 사용자의 도구나 MCP 서버를
     * 움직이지 못하게, 도구·MCP·저장 세션·슬래시 명령을 모두 끄고 한두 턴 안에 끝내게 한다.
     * 오래된 Claude Code 는 모르는 옵션에서 실패하므로, --help 에 있는 옵션만 붙인다.
     */
    List<String> isolationFlags(List<String> base) {
        List<String> f = isolation;
        if (f != null && base.equals(isolationFor)) return f;
        String help = helpText(base);
        f = isolationFlagsFor(help);
        isolation = f;
        isolationFor = base;
        log.info("claude 실행 격리 옵션: {}", f.isEmpty() ? "(지원하는 옵션 없음 — Claude Code 업데이트 권장)" : f);
        return f;
    }

    static List<String> isolationFlagsFor(String help) {
        List<String> f = new ArrayList<>();
        if (help.contains("--disallowedTools") || help.contains("--disallowed-tools")) {
            f.add("--disallowedTools");
            f.add("*");
        }
        if (help.contains("--strict-mcp-config")) f.add("--strict-mcp-config");
        if (help.contains("--no-session-persistence")) f.add("--no-session-persistence");
        if (help.contains("--disable-slash-commands")) f.add("--disable-slash-commands");
        if (help.contains("--max-turns")) {
            f.add("--max-turns");
            f.add("2");
        }
        return List.copyOf(f);
    }

    /** 설정 화면 표시용: 도구·MCP 차단이 적용되는지 */
    public boolean isolated() {
        try {
            List<String> f = isolationFlags(resolveCommand());
            return f.contains("--disallowedTools") && f.contains("--strict-mcp-config");
        } catch (Exception e) {
            return false;
        }
    }

    private String helpText(List<String> base) {
        String h = CliProcess.quiet(CliProcess.append(base, "--help"), workDir, 20);
        return h == null ? "" : h;
    }

    /** 지금 쓰는 claude 실행 명령 (설정 화면 표시용) */
    public String describeCommand() {
        try {
            return String.join(" ", resolveCommand());
        } catch (Exception e) {
            return "(찾지 못함)";
        }
    }

    /**
     * 설정에 경로가 있으면 그것을 쓰고, 없으면 찾는다. Windows 에서는 claude.exe / claude.cmd 위치를 찾는다
     * (npm 으로 설치하면 claude.cmd 라서 Java 가 이름만으로는 실행하지 못하기 때문).
     */
    private volatile List<String> resolvedFor;

    List<String> resolveCommand() {
        List<String> configured = cfg.claudeCommand();
        List<String> r = resolved;
        if (r != null && java.util.Objects.equals(configured, resolvedFor)) return r; // 설정이 바뀌면 다시 찾는다
        resolvedFor = configured;
        isolation = null; // 실행 파일이 바뀌면 지원 옵션도 다시 확인
        if (configured != null) {
            r = configured;
        } else if (WINDOWS) {
            r = findOnWindows();
            log.info("claude 실행 명령: {}", r);
        } else {
            r = List.of("claude");
        }
        resolved = r;
        return r;
    }

    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase().contains("win");

    private List<String> findOnWindows() {
        String home = System.getProperty("user.home");
        String appData = System.getenv("APPDATA");
        List<String> extra = new ArrayList<>();
        extra.add(home + "\\.local\\bin\\claude.exe");
        if (appData != null) extra.add(appData + "\\npm\\claude.cmd");
        extra.add(home + "\\AppData\\Roaming\\npm\\claude.cmd");
        return CliProcess.locate("claude", extra);
    }

    /** 설치 여부·버전 확인용 (설정 화면의 자동 감지) */
    public String version() {
        String v = CliProcess.quiet(CliProcess.append(resolveCommand(), "--version"), workDir, 15);
        return v == null ? null : v.lines().findFirst().orElse("").trim();
    }

    private static boolean looksLikeAuthProblem(String msg) {
        String m = msg.toLowerCase();
        return m.contains("login") || m.contains("log in") || m.contains("not signed in") || m.contains("authentication")
                || m.contains("api key") || m.contains("credit balance") || m.contains("unauthorized");
    }



    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
