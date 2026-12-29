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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.stream.Stream;

/**
 * OpenAI Codex CLI(codex exec)를 호출한다. 로그인한 Codex 계정을 그대로 쓰므로 API 키가 필요 없다.
 * 세션 저장 안 함·사용자 설정(MCP 등) 무시로, 빈 작업 폴더에서 실행한다.
 * 읽기 전용 샌드박스는 쓰기만 막고 PC 의 파일 읽기는 막지 못한다. 그래서 커밋에 섞인 지시문이 파일을 읽어 내보내지
 * 못하게 명령 실행·이미지 파일 읽기·앱 연결·웹 검색 도구를 끈다. 명령 실행을 끌 수 없는 버전이면 부르지 않는다.
 */
@Component
public final class CodexCliEngine implements LlmEngine {

    private static final Logger log = LoggerFactory.getLogger(CodexCliEngine.class);
    /** 이것을 끌 수 없으면 부르지 않는다. 둘 중 하나만 남아도 명령을 실행할 수 있다 */
    private static final List<String> MUST_OFF = List.of("shell_tool", "unified_exec");
    /** 이 버전에 있으면 끈다 */
    private static final List<String> ALSO_OFF = List.of("view_image", "apps");
    private static final String UPDATE = "터미널에서 npm install -g @openai/codex@latest 로 업데이트하세요 (다른 방법으로 설치했다면 그 방법으로)";
    private final RuntimeConfig cfg;
    private final ObjectMapper om;
    private final int timeoutSeconds;
    private final Path workDir;
    private volatile List<String> resolved;
    private volatile String resolvedFor = "";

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
        try {
            cmd.addAll(safetyFlags());
        } catch (CliProcess.StartFailed e) {
            throw notStarted(e);
        }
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
            throw notStarted(e);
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

    private LlmUnavailableException notStarted(CliProcess.StartFailed e) {
        resolved = null;
        return new LlmUnavailableException("codex 명령을 실행하지 못했습니다. 설정 화면에서 '다시 감지'를 누르거나 'codex 경로'를 적어 주세요", e);
    }

    /**
     * 설치된 버전이 아는 옵션만 붙인다 (모르는 옵션·기능 이름에서 실패하므로).
     * 기억하지 않고 부를 때마다 확인한다: 앱이 켜진 동안 Codex 가 업데이트되면 새로 생긴 도구를 놓친다.
     * @throws LlmUnavailableException 명령 실행을 끌 수 없거나, 끌 수 있는지 확인하지 못했을 때
     */
    List<String> safetyFlags() throws CliProcess.StartFailed {
        List<String> base = resolveCommand();
        // 하나에 2초쯤 걸려서 함께 돌린다
        FutureTask<String> help = new FutureTask<>(() -> check(CliProcess.append(base, "exec", "--help")));
        Thread t = new Thread(help, "codex-help");
        t.setDaemon(true);
        t.start();
        String features = check(CliProcess.append(base, "features", "list"));
        try {
            List<String> f = safetyFlagsFor(help.get(), features);
            log.debug("codex 실행 옵션: {}", f);
            return f;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmUnavailableException("codex 확인이 중단되었습니다", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof CliProcess.StartFailed s) throw s;
            if (e.getCause() instanceof LlmUnavailableException u) throw u;
            throw new LlmUnavailableException("codex 의 옵션을 확인하지 못했습니다: " + e.getCause(), e);
        }
    }

    /** 확인용 명령의 출력. 실패한 출력으로 판단하지 않게 종료 코드까지 본다 */
    private String check(List<String> cmd) throws CliProcess.StartFailed {
        CliProcess.Result r;
        try {
            r = CliProcess.run(cmd, workDir, null, 20);
        } catch (CliProcess.StartFailed e) {
            throw e;
        } catch (IOException e) {
            throw new LlmUnavailableException("codex 의 도구를 끌 수 있는지 확인하지 못해 부르지 않았습니다: " + e.getMessage(), e);
        }
        if (r.ok()) return r.stdout();
        throw new LlmUnavailableException("codex 의 도구를 끌 수 있는지 확인하지 못해 부르지 않았습니다. 오래된 버전이면 " + UPDATE
                + ": " + errorText(r));
    }

    static List<String> safetyFlagsFor(String help, String features) {
        Set<String> known = switchable(features);
        if (!help.contains("--disable") || !known.containsAll(MUST_OFF)) {
            throw new LlmUnavailableException("설치된 Codex 는 명령 실행을 끌 수 없는 버전이라 부르지 않았습니다. " + UPDATE);
        }
        List<String> f = new ArrayList<>();
        f.add("--sandbox");
        f.add("read-only");
        if (help.contains("--skip-git-repo-check")) f.add("--skip-git-repo-check");
        if (help.contains("--ephemeral")) f.add("--ephemeral");
        if (help.contains("--ignore-user-config")) f.add("--ignore-user-config");
        f.addAll(help.contains("--web-search") ? List.of("--web-search", "disabled") : List.of("-c", "web_search=disabled"));
        Stream.concat(MUST_OFF.stream(), ALSO_OFF.stream()).filter(known::contains).forEach(n -> {
            f.add("--disable");
            f.add(n);
        });
        return List.copyOf(f);
    }

    /**
     * codex features list 의 줄은 "이름 단계 켜짐여부". 단계가 removed 인 것은 꺼도 효과가 없으므로 뺀다.
     * 켜짐 여부는 보지 않는다: 여기서는 사용자 설정이 반영되지만 exec 는 그 설정을 무시하고 실행한다.
     */
    private static Set<String> switchable(String features) {
        Set<String> names = new HashSet<>();
        for (String line : features.split("\\R")) {
            String[] w = line.trim().split("\\s+");
            if (w.length >= 3 && w[w.length - 1].matches("true|false") && !w[1].equals("removed")) names.add(w[0]);
        }
        return names;
    }

    /** 부를 수 없는 버전이면 그 이유, 부를 수 있으면 null */
    public String unusableReason() {
        try {
            safetyFlags();
            return null;
        } catch (LlmUnavailableException | CliProcess.StartFailed e) {
            return e.getMessage();
        }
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
