package dev.careerlog.llm;

/**
 * LLM 자체를 부를 수 없는 상태 (명령을 못 찾음, 로그인 안 됨, 서버 꺼짐 등).
 * 커밋 탓이 아니므로 커밋을 '실패'로 표시하지 않고 대기 상태로 둔다.
 */
public class LlmUnavailableException extends LlmException {
    public LlmUnavailableException(String message) {
        super(message);
    }

    public LlmUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
