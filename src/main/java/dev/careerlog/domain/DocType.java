package dev.careerlog.domain;

import java.util.LinkedHashMap;
import java.util.Map;

public final class DocType {
    public static final String EVAL = "EVAL";
    public static final String RESUME = "RESUME";
    public static final String CAREER = "CAREER";
    public static final String PORTFOLIO = "PORTFOLIO";

    public static final Map<String, String> LABELS = new LinkedHashMap<>();

    static {
        LABELS.put(EVAL, "인사평가 실적");
        LABELS.put(RESUME, "이력서 bullet");
        LABELS.put(CAREER, "경력기술서");
        LABELS.put(PORTFOLIO, "포트폴리오 케이스 스터디");
    }

    public static final Map<String, String> ROLES = new LinkedHashMap<>();

    static {
        ROLES.put("backend", "백엔드 개발자");
        ROLES.put("data", "데이터 엔지니어");
        ROLES.put("devops", "DevOps / 클라우드 엔지니어");
    }

    private DocType() {}

    public static String label(String type) {
        return LABELS.getOrDefault(type, type);
    }

    public static String roleLabel(String role) {
        return role == null ? "" : ROLES.getOrDefault(role, role);
    }
}
