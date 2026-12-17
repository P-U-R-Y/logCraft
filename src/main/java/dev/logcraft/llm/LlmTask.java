package dev.logcraft.llm;

/** LLM에 맡기는 일의 종류. 커밋 분석만 코드를 읽고, 나머지는 요약 텍스트만 다룬다. */
public enum LlmTask {
    COMMIT_ANALYSIS(true),
    WORK_GROUPING(false),
    WORK_SUMMARY(false),
    DOCUMENT(false),
    ASSISTANT(false),
    SANITIZE(false),
    /** 설정 도우미: 문서 종류 초안, 정제할 이름 찾기 */
    SUGGEST(false),
    PING(false);

    private final boolean readsCode;

    LlmTask(boolean readsCode) {
        this.readsCode = readsCode;
    }

    public boolean readsCode() {
        return readsCode;
    }
}
