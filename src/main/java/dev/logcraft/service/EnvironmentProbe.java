package dev.logcraft.service;

import java.io.IOException;
import java.util.function.Supplier;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import dev.logcraft.config.AppProperties;
import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.llm.ClaudeCliEngine;
import dev.logcraft.llm.CodexCliEngine;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * 이 PC 에서 쓸 수 있는 AI 도구를 찾아 추천 설정을 만든다.
 * 사용자가 경로·모델 이름을 몰라도 시작할 수 있게 하는 것이 목적이고, 결정은 사용자가 바꿀 수 있다.
 * (비밀값은 읽지 않는다: API 키는 '있는지'만 본다)
 */
@Service
public class EnvironmentProbe {

    /** 찾은 도구 하나 */
    public record Tool(String engine, String label, boolean available, String detail, String hint) {}

    public record Report(List<Tool> tools, String recommended, OffsetDateTime checkedAt) {
        public Optional<Tool> tool(String engine) {
            return tools.stream().filter(t -> t.engine().equals(engine)).findFirst();
        }

        public String recommendedLabel() {
            return recommended == null ? null : tool(recommended).map(Tool::label).orElse(recommended);
        }
    }

    /** 추천 순서: 구독 로그인을 그대로 쓰는 CLI → API 키 → 로컬 모델 */
    static final List<String> PRIORITY = List.of("claude-cli", "codex-cli", "anthropic", "ollama");

    private final ClaudeCliEngine claude;
    private final CodexCliEngine codex;
    private final RuntimeConfig cfg;
    private final AppProperties app;
    private final ObjectMapper om;
    private volatile Report cached;

    public EnvironmentProbe(ClaudeCliEngine claude, CodexCliEngine codex, RuntimeConfig cfg, AppProperties app, ObjectMapper om) {
        this.claude = claude;
        this.codex = codex;
        this.cfg = cfg;
        this.app = app;
        this.om = om;
    }

    /** 1분 안에 확인한 결과가 있으면 그대로 (명령 실행은 몇 초 걸린다) */
    public Report report(boolean refresh) {
        Report r = cached;
        if (!refresh && r != null && r.checkedAt().isAfter(OffsetDateTime.now().minusMinutes(1))) return r;
        r = detect();
        cached = r;
        return r;
    }

    public Report cachedOrNull() {
        return cached;
    }

    private Report detect() {
        List<Tool> tools = new ArrayList<>();

        String cv = safely("claude", claude::version);
        boolean claudeOk = cv != null && cv.matches("(?s).*\\d+\\.\\d+.*");
        tools.add(new Tool("claude-cli", "Claude Code", claudeOk,
                claudeOk ? cv + " · " + safely("claude", claude::describeCommand) : "찾지 못함",
                claudeOk ? "로그인 여부는 '연결 테스트'로 확인합니다" : "Claude Code를 설치하고 터미널에서 claude를 한 번 실행해 로그인하세요"));

        String xv = safely("codex", codex::version);
        boolean codexInstalled = xv != null && xv.matches("(?s).*\\d+\\.\\d+.*");
        Boolean codexLogin = codexInstalled ? safely("codex", codex::loggedIn) : null;
        boolean codexLoggedIn = codexInstalled && !Boolean.FALSE.equals(codexLogin);
        // 명령 실행을 끌 수 없는 버전은 부르지 않으므로 고르지도 않는다
        String codexProblem = codexLoggedIn ? safely("codex", codex::unusableReason) : null;
        boolean codexOk = codexLoggedIn && codexProblem == null;
        tools.add(new Tool("codex-cli", "Codex", codexOk,
                !codexInstalled ? "찾지 못함" : xv + (Boolean.FALSE.equals(codexLogin) ? " · 로그인 안 됨" : " · 로그인됨"),
                !codexInstalled ? "Codex CLI를 설치하면 자동으로 찾습니다" : (!codexLoggedIn ? "터미널에서 codex login 으로 로그인하세요" : codexOk ? "" : codexProblem)));

        String key = app.llm().anthropic() == null ? null : app.llm().anthropic().apiKey();
        boolean keyOk = key != null && !key.isBlank();
        tools.add(new Tool("anthropic", "Anthropic API", keyOk,
                keyOk ? "환경 변수 ANTHROPIC_API_KEY 있음 (값은 읽지 않음)" : "환경 변수 없음",
                keyOk ? "API 사용량만큼 과금됩니다" : "API 키로 쓰려면 환경 변수 ANTHROPIC_API_KEY를 지정하고 다시 실행하세요"));

        List<String> models = ollamaModels();
        boolean ollamaOk = !models.isEmpty();
        tools.add(new Tool("ollama", "Ollama (내 PC 모델)", ollamaOk,
                ollamaOk ? "모델 " + String.join(", ", models.subList(0, Math.min(3, models.size()))) : "실행 중이 아님",
                ollamaOk ? "코드가 PC 밖으로 나가지 않습니다" : "코드를 밖으로 보낼 수 없다면 Ollama를 설치하고 모델을 받아 두세요"));

        String rec = null;
        for (String e : PRIORITY) {
            if (tools.stream().anyMatch(t -> t.engine().equals(e) && t.available())) {
                rec = e;
                break;
            }
        }
        return new Report(List.copyOf(tools), rec, OffsetDateTime.now());
    }

    /**
     * 도구 하나를 확인하다 생긴 문제가 설정 화면 전체를 깨뜨리지 않게 한다.
     * 그 도구는 '찾지 못함'으로 보이고, 원인은 로그에 남는다.
     */
    private static <T> T safely(String tool, Supplier<T> check) {
        try {
            return check.get();
        } catch (RuntimeException e) {
            LoggerFactory.getLogger(EnvironmentProbe.class).warn("{} 확인 실패: {}", tool, e.toString());
            return null;
        }
    }

    private List<String> ollamaModels() {
        try {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            HttpRequest req = HttpRequest.newBuilder(URI.create(cfg.ollamaBaseUrl().replaceAll("/+$", "") + "/api/tags"))
                    .timeout(Duration.ofSeconds(3)).GET().build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) return List.of();
            List<String> out = new ArrayList<>();
            for (JsonNode m : om.readTree(res.body()).path("models")) out.add(m.path("name").asString(""));
            return out;
        } catch (IOException | RuntimeException e) {
            return List.of();   // Ollama 가 없거나 응답이 이상하면 모델 없음
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return List.of();
        }
    }

    /**
     * 추천 설정 적용. 커밋 분석과 나머지 작업에 같은 엔진을 쓰고, Ollama 면 설치된 모델을 고른다.
     * @param localOnlyForCode true 면 코드를 읽는 커밋 분석만은 PC 안의 모델(Ollama)로
     */
    public String apply(Report r, boolean localOnlyForCode) {
        if (r.recommended() == null) {
            throw new IllegalStateException("쓸 수 있는 AI 도구를 찾지 못했습니다. 아래 안내대로 하나를 설치·로그인한 뒤 '다시 감지'를 누르세요");
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put(RuntimeConfig.Keys.WRITER_ENGINE, r.recommended());
        String commit = r.recommended();
        if (localOnlyForCode) {
            if (r.tool("ollama").map(Tool::available).orElse(false)) commit = "ollama";
            else throw new IllegalStateException("코드를 PC 밖으로 보내지 않으려면 Ollama가 필요합니다. Ollama를 실행한 뒤 다시 시도하세요");
        }
        v.put(RuntimeConfig.Keys.COMMIT_ENGINE, commit);
        if ("ollama".equals(commit) || "ollama".equals(r.recommended())) {
            List<String> models = ollamaModels();
            if (!models.isEmpty() && !models.contains(cfg.ollamaModel())) v.put(RuntimeConfig.Keys.OLLAMA_MODEL, models.get(0));
        }
        cfg.save(v);
        String label = r.recommendedLabel();
        return commit.equals(r.recommended())
                ? label + " 로 설정했습니다"
                : "커밋 분석은 Ollama(내 PC), 나머지는 " + label + " 로 설정했습니다";
    }
}
