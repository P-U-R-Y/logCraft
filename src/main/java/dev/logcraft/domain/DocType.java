package dev.logcraft.domain;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 기본으로 제공하는 문서 종류. 사용자가 정의한 종류는 DocumentTypes 가 함께 다룬다 */
public final class DocType {
    public static final String REPORT = "REPORT";
    public static final String EVAL = "EVAL";
    public static final String RESUME = "RESUME";
    public static final String CAREER = "CAREER";
    public static final String PORTFOLIO = "PORTFOLIO";

    /** 화면에 보이는 순서 */
    public static final List<String> ORDER = List.of(REPORT, EVAL, PORTFOLIO, CAREER, RESUME);

    public static final Map<String, String> LABELS = new LinkedHashMap<>();

    static {
        LABELS.put(REPORT, "기간 업무 보고");
        LABELS.put(EVAL, "성과 정리");
        LABELS.put(PORTFOLIO, "프로젝트 회고");
        LABELS.put(CAREER, "경력 기술");
        LABELS.put(RESUME, "이력서 항목");
    }

    /** 회사 밖 독자용 (고객사·내부 이름을 일반화) */
    private static final Set<String> EXTERNAL = Set.of(RESUME, CAREER, PORTFOLIO);

    private DocType() {}

    public static String label(String type) {
        return LABELS.getOrDefault(type, type);
    }

    public static boolean isExternal(String type) {
        return EXTERNAL.contains(type);
    }

    /** 문서에 저장된 '강조할 관점'을 화면용으로 */
    public static String focusLabel(String focus) {
        return focus == null || focus.isBlank() ? "관점 지정 없음" : focus;
    }
}
