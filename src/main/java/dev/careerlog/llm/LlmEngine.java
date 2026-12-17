package dev.careerlog.llm;

public interface LlmEngine {

    /** 설정에서 쓰는 이름 (claude-cli, anthropic, ollama, mock) */
    String name();

    /** 결과 기록용 모델 이름 */
    String modelLabel(LlmTask task);

    /**
     * @param task   일의 종류 (커밋 분석이면 가벼운 모델을 쓸 수 있음)
     * @param system 지시
     * @param user   입력 데이터
     * @return 모델의 답 (텍스트)
     */
    String complete(LlmTask task, String system, String user);
}
