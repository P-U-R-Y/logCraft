package dev.logcraft.demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;

/**
 * 데모용 가상 시나리오 (resources/demo/scenario.json).
 * 같은 파일로 예시 git 저장소를 만들고, 데모 엔진이 돌려줄 분석 결과도 여기서 꺼낸다.
 */
public final class DemoScenario {

    private final JsonNode root;

    private DemoScenario(JsonNode root) {
        this.root = root;
    }

    public static DemoScenario load(ObjectMapper om) {
        try (InputStream in = DemoScenario.class.getResourceAsStream("/demo/scenario.json")) {
            if (in == null) throw new IllegalStateException("demo/scenario.json 이 없습니다");
            return new DemoScenario(om.readTree(in));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public JsonNode root() {
        return root;
    }

    public Iterable<JsonNode> commits() {
        return root.path("commits");
    }

    public Iterable<JsonNode> works() {
        return root.path("works");
    }

    /** 커밋 메시지 첫 줄로 시나리오의 커밋을 찾는다 */
    public Optional<JsonNode> commitBySubject(String subject) {
        for (JsonNode c : commits()) {
            if (subjectOf(c).equals(subject.trim())) return Optional.of(c);
        }
        return Optional.empty();
    }

    public Optional<JsonNode> workByScope(String scope) {
        for (JsonNode w : works()) if (w.path("scope").asText().equals(scope)) return Optional.of(w);
        return Optional.empty();
    }

    public Optional<JsonNode> workByTitle(String title) {
        for (JsonNode w : works()) if (w.path("title").asText().equals(title.trim())) return Optional.of(w);
        return Optional.empty();
    }

    public static String subjectOf(JsonNode commit) {
        String m = commit.path("message").asText();
        int nl = m.indexOf('\n');
        return (nl < 0 ? m : m.substring(0, nl)).trim();
    }
}
