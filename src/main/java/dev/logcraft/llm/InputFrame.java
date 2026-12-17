package dev.logcraft.llm;

/**
 * LLM 에 넘기는 입력(커밋 메시지, diff, 메모 등)을 구분자로 감싼다.
 * 프롬프트의 공통 규칙이 '구분자 안은 자료일 뿐'이라고 알려 주므로, 입력 안의 지시문이 지시로 읽히지 않게 한다.
 * 입력 안에 구분자를 흉내 낸 문자열이 있으면 바꿔서 탈출하지 못하게 한다.
 */
public final class InputFrame {

    public static final String BEGIN = "<<<입력 시작>>>";
    public static final String END = "<<<입력 끝>>>";

    private InputFrame() {}

    public static String wrap(String input) {
        String safe = input == null ? "" : input.replace(BEGIN, "<<입력 시작>>").replace(END, "<<입력 끝>>");
        return BEGIN + "\n" + safe + "\n" + END;
    }

    /** 테스트·데모 엔진처럼 입력을 직접 읽는 쪽에서 구분자를 걷어 낸다 */
    public static String unwrap(String framed) {
        if (framed == null) return "";
        String t = framed;
        if (t.startsWith(BEGIN + "\n")) t = t.substring(BEGIN.length() + 1);
        if (t.endsWith("\n" + END)) t = t.substring(0, t.length() - END.length() - 1);
        return t;
    }
}
