package dev.careerlog.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.careerlog.config.AppProperties;
import dev.careerlog.config.RuntimeConfig;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** 로컬 Ollama. 코드가 PC 밖으로 나가지 않는다. */
@Component
public class OllamaEngine implements LlmEngine {

    private final AppProperties.Ollama props;
    private final ObjectMapper om;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .proxy(HttpClient.Builder.NO_PROXY)
            .build();

    private final RuntimeConfig cfg;

    public OllamaEngine(AppProperties app, RuntimeConfig cfg, ObjectMapper om) {
        this.props = app.llm().ollama();
        this.cfg = cfg;
        this.om = om;
    }

    @Override
    public String name() {
        return "ollama";
    }

    @Override
    public String modelLabel(LlmTask task) {
        return "ollama:" + cfg.ollamaModel();
    }

    @Override
    public String complete(LlmTask task, String system, String user) {
        try {
            ObjectNode body = om.createObjectNode();
            body.put("model", cfg.ollamaModel());
            body.put("stream", false);
            ArrayNode messages = body.putArray("messages");
            messages.addObject().put("role", "system").put("content", system);
            messages.addObject().put("role", "user").put("content", user);
            HttpRequest req = HttpRequest.newBuilder(URI.create(cfg.ollamaBaseUrl() + "/api/chat"))
                    .timeout(Duration.ofSeconds(props.timeoutSeconds()))
                    .header("content-type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(om.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (res.statusCode() / 100 != 2) {
                throw new LlmException("Ollama " + res.statusCode() + ": " + res.body());
            }
            var root = om.readTree(res.body());
            LlmUsageCapture.set(new LlmUsageCapture.Usage(cfg.ollamaModel(),
                    root.path("prompt_eval_count").asLong(0), root.path("eval_count").asLong(0), 0, 0,
                    null, root.path("total_duration").asLong(0) / 1_000_000));
            return root.path("message").path("content").asText();
        } catch (LlmException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException("중단됨", e);
        } catch (java.io.IOException e) {
            throw new LlmUnavailableException("Ollama에 연결하지 못했습니다 (ollama serve 실행 여부 확인): " + e.getMessage(), e);
        } catch (Exception e) {
            throw new LlmException("Ollama 호출 실패: " + e.getMessage(), e);
        }
    }
}
