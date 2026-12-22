package dev.logcraft.llm;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import dev.logcraft.config.AppProperties;
import dev.logcraft.config.RuntimeConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * OpenAI Codex CLI(codex exec)를 호출한다. 로그인한 Codex 계정을 그대로 쓰므로 API 키가 필요 없다.
 * 읽기 전용 샌드박스·세션 저장 안 함·사용자 설정(MCP 등) 무시로 실행하고, 빈 작업 폴더에서 돌려
 * 어떤 저장소의 파일도 읽거나 바꾸지 못하게 한다.
 */
@Component
public final class CodexCliEngine implements LlmEngine {

    private static final Logger log = LoggerFactory.getLogger(CodexCliEngine.class);
    private final RuntimeConfig cfg;
    private final ObjectMapper om;
    private final int timeoutSeconds;
    private final Path workDir;
    private volatile List<String> resolved;
    private volatile String resolvedFor = "";
    private volatile List<String> flags;

    public CodexCliEngine(AppProperties app, RuntimeConfig cfg, ObjectMapper om) throws IOException {
        this.cfg = cfg;
        this.om = om;
        this.timeoutSeconds = app.llm().codexCli() == null ? 300 : Math.max(30, app.llm().codexCli().timeoutSeconds());
        this.workDir = Files.createDirectories(Path.of(System.getProperty("java.io.tmpdir"), "logcraft-llm-codex"));
    }

    @Override
    public String name() {
        return "codex-cli";
    }

    @Override
    public String modelLabel(LlmTask task) {
        String m = cfg.codexModel();
        return "codex-cli" + (m == null || m.isBlank() ? "" : ":" + m);
    }

    @Override
    public String complete(LlmTask task, String system, String user) {
        List<String> cmd = new ArrayList<>(resolveCommand());
        cmd.add("exec");
        cmd.addAll(safetyFlags());
        String model = cfg.codexModel();
        if (model != null && !model.isBlank()) {
            cmd.add("-m");
            cmd.add(model.trim());
        }
        Path last;
        try {
            last = Files.createTempFile(workDir, "last-", ".txt");
        } catch (IOException e) {
            throw new LlmException("임시 파일을 만들지 못했습니다: " + e.getMessage(), e);
        }
        cmd.add("--json");
        cmd.add("-o");
        cmd.add(last.toString());
        cmd.add("-"); // 프롬프트는 stdin 으로
        String stdin = "# 지시\n" + system + "\n\n# 입력\n" + user + "\n\n도구를 쓰거나 파일을 읽지 말고, 지시한 형식의 답만 출력한다.\n";
        try {
            CliProcess.Result r = CliProcess.run(cmd, workDir, stdin, timeoutSeconds);
            captureUsage(r.stdout());
            String answer = Files.exists(last) ? Files.readString(last, StandardCharsets.UTF_8).trim() : "";
            if (r.ok() && !answer.isEmpty()) return answer;
            String msg = "codex 오류: " + errorText(r);
            if (ClaudeCliEngine.looksLikeLimit(msg) || msg.contains("429")) throw new LlmRateLimitException(msg);
            if (looksLikeAuthProblem(msg)) throw new LlmUnavailableException(msg + " — 터미널에서 codex login 으로 로그인하세요");
            throw new LlmException(msg);
        } catch (CliProcess.StartFailed e) {
            resolved = null;
            throw new LlmUnavailableException("codex 명령을 실행하지 못했습니다. 설정 화면에서 '다시 감지'를 누르거나 'codex 경로'를 적어 주세요", e);
        } catch (CliProcess.TimedOut e) {
            throw new LlmException("codex " + e.getMessage(), e);
        } catch (IOException e) {
            throw new LlmException("codex 실행 실패: " + e.getMessage(), e);
        } finally {
            try {
                Files.deleteIfExists(last);
            } catch (IOException ignore) {
            }
        }
    }

    /** 설치된 버전이 아는 옵션만 붙인다 (오래된 버전은 모르는 옵션에서 실패하므로) */
    List<String> safetyFlags() {
        List<String> f = flags;
        if (f != null) return f;
        String help = CliProcess.quiet(CliProcess.append(resolveCommand(), "exec", "--help"), workDir, 20);
        f = safetyFlagsFor(help == null ? "" : help);
        flags = f;
        log.info("codex 실행 옵션: {}", f);
        return f;
    }

    static List<String> safetyFlagsFor(String help) {
        List<String> f = new ArrayList<>();
        f.add("--sandbox");
        f.add("read-only");
        if (help.contains("--skip-git-repo-check")) f.add("--skip-git-repo-check");
        if (help.contains("--ephemeral")) f.add("--ephemeral");
        if (help.contains("--ignore-user-config")) f.add("--ignore-user-config");
        return List.copyOf(f);
    }

    /** JSONL 이벤트 중 turn.completed 의 사용량 */
    private void captureUsage(String jsonl) {
        long in = 0, out = 0, cached = 0;
        boolean any = false;
        for (String line : jsonl.split("\\R")) {
            if (!line.startsWith("{")) continue;
            try {
                JsonNode n = om.readTree(line);
                if ("turn.completed".equals(n.path("type").asString(""))) {
                    JsonNode u = n.path("usage");
                    in += u.path("input_tokens").asLong(0);
                    out += u.path("output_tokens").asLong(0);
                    cached += u.path("cached_input_tokens").asLong(0);
                    any = true;
                }
            } catch (tools.jackson.core.JacksonException ignore) {
                // JSON 이 아닌 줄
            }
        }
        if (any) LlmUsageCapture.set(new LlmUsageCapture.Usage(modelLabel(LlmTask.PING), in - cached, out, 0, cached, null, null));
    }

    private String errorText(CliProcess.Result r) {
        StringBuilder sb = new StringBuilder();
        for (String line : r.stdout().split("\\R")) {
            if (!line.startsWith("{")) continue;
            try {
                JsonNode n = om.readTree(line);
                String type = n.path("type").asString("");
                if (type.contains("error") || type.contains("failed")) {
                    String m = n.path("message").asString(n.path("error").path("message").asString(""));
                    if (!m.isBlank()) sb.append(m).append(' ');
                }
            } catch (tools.jackson.core.JacksonException ignore) {
            }
        }
        if (sb.isEmpty()) sb.append(r.stderr().isBlank() ? "(exit " + r.exit() + ")" : r.stderr());
        String t = sb.toString().trim();
        return t.length() > 600 ? t.substring(0, 600) + "…" : t;
    }

    static boolean looksLikeAuthProblem(String msg) {
        String m = msg.toLowerCase(Locale.ROOT);
        return m.contains("login") || m.contains("not logged in") || m.contains("unauthorized") || m.contains("401")
                || m.contains("api key") || m.contains("authentication");
    }

    // ------------------------------------------------------------------ 찾기·상태
    public List<String> resolveCommand() {
        String configured = cfg.codexPath() == null ? "" : cfg.codexPath();
        List<String> r = resolved;
        if (r != null && configured.equals(resolvedFor)) return r;
        resolvedFor = configured;
        flags = null;
        if (!configured.isBlank()) {
            r = CliProcess.commandFor(configured);
        } else {
            String home = System.getProperty("user.home");
            String appData = System.getenv("APPDATA");
            List<String> extra = new ArrayList<>();
            if (CliProcess.WINDOWS) {
                if (appData != null) extra.add(appData + "\\npm\\codex.cmd");
                extra.add(home + "\\AppData\\Roaming\\npm\\codex.cmd");
            } else {
                extra.add("/opt/homebrew/bin/codex");
                extra.add("/usr/local/bin/codex");
                extra.add(home + "/.local/bin/codex");
            }
            r = CliProcess.locate("codex", extra);
        }
        resolved = r;
        return r;
    }

    public String version() {
        String v = CliProcess.quiet(CliProcess.append(resolveCommand(), "--version"), workDir, 15);
        return v == null ? null : v.lines().findFirst().orElse("").trim();
    }

    /** codex login status: 로그인돼 있으면 0 으로 끝난다. 확인할 수 없으면 null */
    public Boolean loggedIn() {
        try {
            CliProcess.Result r = CliProcess.run(CliProcess.append(resolveCommand(), "login", "status"), workDir, null, 15);
            return r.ok();
        } catch (Exception e) {
            return null;
        }
    }

    public String describeCommand() {
        return String.join(" ", resolveCommand());
    }
}
