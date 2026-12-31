package dev.logcraft.llm;

import java.io.IOException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import dev.logcraft.config.AppProperties;
import dev.logcraft.config.RuntimeConfig;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** Anthropic Messages API 직접 호출. API 키(ANTHROPIC_API_KEY)가 필요하고 사용량만큼 과금된다. */
@Component
public class AnthropicApiEngine implements LlmEngine {

    /** 문서는 작업 수만큼 길어진다. 커밋 분석에 맞춘 기본값(4096)으로는 중간에 잘린다 */
    private static final int DOCUMENT_MAX_TOKENS = 16_000;
    private final AppProperties.Anthropic props;
    private final ObjectMapper om;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();

    private final RuntimeConfig cfg;

    public AnthropicApiEngine(AppProperties app, RuntimeConfig cfg, ObjectMapper om) {
        this.props = app.llm().anthropic();
        this.cfg = cfg;
        this.om = om;
    }

    @Override
    public String name() {
        return "anthropic";
    }

    private String modelFor(LlmTask task) {
        String commit = cfg.anthropicCommitModel();
        return task == LlmTask.COMMIT_ANALYSIS && commit != null && !commit.isBlank() ? commit : cfg.anthropicModel();
    }

    @Override
    public String modelLabel(LlmTask task) {
        return modelFor(task);
    }

    @Override
    public String complete(LlmTask task, String system, String user) {
        if (props.apiKey() == null || props.apiKey().isBlank()) {
            throw new LlmUnavailableException("ANTHROPIC_API_KEY 환경 변수가 없습니다");
        }
        try {
            ObjectNode body = om.createObjectNode();
            body.put("model", modelFor(task));
            body.put("max_tokens", task == LlmTask.DOCUMENT ? Math.max(props.maxTokens(), DOCUMENT_MAX_TOKENS) : props.maxTokens());
            body.put("system", system);
            ObjectNode msg = body.putArray("messages").addObject();
            msg.put("role", "user");
            msg.put("content", user);
            HttpRequest req = HttpRequest.newBuilder(URI.create(props.baseUrl() + "/v1/messages"))
                    .timeout(Duration.ofMinutes(5))
                    .header("x-api-key", props.apiKey())
                    .header("anthropic-version", "2023-06-01")
                    .header("content-type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(om.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (res.statusCode() == 429) {
                throw new LlmRateLimitException("Anthropic API 속도 제한(429): 잠시 후 다시 시도합니다");
            }
            if (res.statusCode() == 401 || res.statusCode() == 403) {
                throw new LlmUnavailableException("Anthropic API 인증 실패 (" + res.statusCode() + "): API 키를 확인하세요");
            }
            if (res.statusCode() / 100 != 2) {
                throw new LlmException("Anthropic API " + res.statusCode() + ": " + res.body());
            }
            JsonNode root = om.readTree(res.body());
            JsonNode u = root.path("usage");
            LlmUsageCapture.set(new LlmUsageCapture.Usage(root.path("model").asString(modelFor(task)),
                    u.path("input_tokens").asLong(0), u.path("output_tokens").asLong(0),
                    u.path("cache_creation_input_tokens").asLong(0), u.path("cache_read_input_tokens").asLong(0),
                    null, null));
            if (task == LlmTask.DOCUMENT && "max_tokens".equals(root.path("stop_reason").asString(""))) {
                throw new LlmException("답이 길어 중간에서 잘렸습니다");   // 잘린 글을 다 쓴 것처럼 돌려주지 않는다
            }
            StringBuilder sb = new StringBuilder();
            for (JsonNode c : root.path("content")) {
                if ("text".equals(c.path("type").asString(""))) sb.append(c.path("text").asString(""));
            }
            return sb.toString();
        } catch (LlmException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException("중단됨", e);
        } catch (IOException e) {
            throw new LlmUnavailableException("Anthropic API에 연결하지 못했습니다: " + e.getMessage(), e);
        } catch (Exception e) {
            throw new LlmException("Anthropic API 호출 실패: " + e.getMessage(), e);
        }
    }
}
