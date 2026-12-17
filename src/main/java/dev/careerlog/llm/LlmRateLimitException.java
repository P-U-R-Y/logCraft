package dev.careerlog.llm;

/** 구독의 5시간·주간 한도나 API 속도 제한에 걸림. 자동 분석을 잠시 멈춘다. */
public class LlmRateLimitException extends LlmUnavailableException {
    public LlmRateLimitException(String message) {
        super(message);
    }
}
