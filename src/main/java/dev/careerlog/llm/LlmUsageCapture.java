package dev.careerlog.llm;

/**
 * 엔진이 호출 1번의 사용량을 남기는 곳. 호출은 같은 스레드에서 동기로 끝나므로 ThreadLocal로 넘긴다.
 * LlmRouter가 호출 직후 꺼내서 DB에 기록한다.
 */
public final class LlmUsageCapture {

    /** 비용은 Claude Code가 API 정가로 계산한 추정치. 구독 사용자에게는 청구 금액이 아니다. */
    public record Usage(String model, long inputTokens, long outputTokens, long cacheCreationTokens,
                        long cacheReadTokens, Double costUsd, Long durationMs) {
        public long totalTokens() {
            return inputTokens + outputTokens + cacheCreationTokens + cacheReadTokens;
        }
    }

    private static final ThreadLocal<Usage> CURRENT = new ThreadLocal<>();

    private LlmUsageCapture() {}

    public static void set(Usage u) {
        CURRENT.set(u);
    }

    public static Usage take() {
        Usage u = CURRENT.get();
        CURRENT.remove();
        return u;
    }
}
