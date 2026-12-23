package dev.logcraft.llm;

/** LLM에 맡기는 일의 종류. 커밋 분석만 코드를 읽고, 나머지는 요약 텍스트만 다룬다. */
public enum LlmTask {
    COMMIT_ANALYSIS(true, "커밋 분석"),
    WORK_GROUPING(false, "작업 묶기"),
    WORK_SUMMARY(false, "작업 요약"),
    DOCUMENT(false, "문서 만들기"),
    ASSISTANT(false, "AI 비서"),
    SANITIZE(false, "내보내기 정제"),
    /** 설정 도우미: 문서 종류 초안, 정제할 이름 찾기 */
    SUGGEST(false, "설정 도우미"),
    PING(false, "연결 테스트");

    private final boolean readsCode;
    private final String label;

    LlmTask(boolean readsCode, String label) {
        this.label = label;
        this.readsCode = readsCode;
    }

    public String label() {
        return label;
    }

    public boolean readsCode() {
        return readsCode;
    }
}
