package dev.careerlog.domain;

/** 내보내기 정제용 치환 규칙 (예: 고객사명 → '유통사 고객사') */
public class MaskRule {
    public Long id;
    public String pattern;
    public String replacement;
    public boolean isRegex;
}
