package dev.logcraft.llm;

import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 테스트용 가짜 엔진. LLM 없이 전체 흐름(수집 → 분석 → 묶기 → 문서 → 내보내기)을 확인할 때 쓴다.
 * app.llm.commit-engine / writer-engine 을 mock 으로 바꾸면 동작한다.
 */
@Component
public class MockEngine implements LlmEngine {

    private static final Pattern HASH = Pattern.compile("\\[([0-9a-f]{40})]");
    private static final Pattern WORK_ID = Pattern.compile("\\[W(\\d+)]");

    @Override
    public String name() {
        return "mock";
    }

    @Override
    public String modelLabel(LlmTask task) {
        return "mock";
    }

    @Override
    public String complete(LlmTask task, String system, String framed) {
        String user = InputFrame.unwrap(framed);
        // 화면 확인용 가짜 사용량 (글자 수 기준 대략치, 비용 없음)
        LlmUsageCapture.set(new LlmUsageCapture.Usage("mock", (system.length() + user.length()) / 3, 300, 0, 0, null, 50L));
        return switch (task) {
            case COMMIT_ANALYSIS -> """
                    {"summary":"(mock) 커밋 내용을 요약한 문장입니다.","type":"기능","problem":null,
                     "action":"(mock) 변경 내용","tech":["Java"],"result":null,"resume_value":"중",
                     "missing":["개선 효과 수치"],"draft":"(mock) [결과] 를 위해 기능을 구현 (Java)"}
                    """;
            case WORK_GROUPING -> {
                Set<String> hashes = new LinkedHashSet<>();
                Matcher m = HASH.matcher(user);
                while (m.find()) hashes.add(m.group(1));
                StringBuilder sb = new StringBuilder("{\"groups\":[{\"title\":\"(mock) 묶인 작업\",\"hashes\":[");
                int i = 0;
                for (String h : hashes) sb.append(i++ == 0 ? "" : ",").append('"').append(h).append('"');
                yield sb.append("]}]}").toString();
            }
            case WORK_SUMMARY -> """
                    {"problem":"(mock) 해결하려던 문제","solution":"(mock) 해결 방법","result":null,
                     "tech_stack":["Java","PostgreSQL"],"impact":"중","resume_candidate":true,
                     "questions":["개선 전후 수치가 있나요?"]}
                    """;
            case DOCUMENT -> {
                if (system.contains("(문서 번역)")) yield "(mock 번역)\n\n" + user.strip();
                StringBuilder sb = new StringBuilder("## (mock) 문서\n\n");
                Matcher m = WORK_ID.matcher(user);
                Set<String> ids = new LinkedHashSet<>();
                while (m.find()) ids.add(m.group(1));
                for (String id : ids) sb.append("- (mock) 작업 요약 문장 (근거: W").append(id).append(")\n");
                yield sb.toString();
            }
            case ASSISTANT -> "(mock) 비서 답변입니다. 실제 엔진으로 바꾸면 정리된 답이 나옵니다.";
            case SANITIZE -> user.replaceFirst("(?s)^.*?# 원문\\n", "");
            case SUGGEST -> system.contains("문서 종류")
                    ? "{\"name\":\"(mock) 주간 보고\",\"instruction\":\"(mock) '## 이번 주 한 일' 한 칸, 작업마다 한 줄\",\"external\":false}"
                    : "{\"terms\":[]}";
            case PING -> "OK";
        };
    }
}
