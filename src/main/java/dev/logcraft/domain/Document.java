package dev.logcraft.domain;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.time.LocalDate;
import java.time.OffsetDateTime;

/** 생성한 문서 */
public class Document {
    public Long id;
    /** 기본 종류 코드(REPORT, EVAL …) 또는 사용자 정의 종류 T{id} */
    public String type;
    /** 만들 때의 종류 이름 */
    public String typeLabel;
    /** 강조할 관점 (자유 입력, 예전 버전은 직무 코드) */
    public String targetRole;
    public LocalDate periodFrom;
    public LocalDate periodTo;
    public String title;
    public String contentMd;
    public String model;
    public String promptVersion;
    public OffsetDateTime createdAt;
    /** 쓴 언어 코드 (ko / en / ja) */
    public String lang;
    /** 내보내기에 포함 (기본은 꺼짐: 표시한 문서만 정제해서 내보낸다) */
    public boolean exportable;

    /** 문서를 쓸 수 있는 언어. 코드 → 화면 이름 (프롬프트에도 이 이름으로 넘긴다) */
    public static final Map<String, String> LANGUAGES;

    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("ko", "한국어");
        m.put("en", "English");
        m.put("ja", "日本語");
        LANGUAGES = Collections.unmodifiableMap(m);
    }

    public static String normalizeLang(String code) {
        return code != null && LANGUAGES.containsKey(code) ? code : "ko";
    }

    public String langLabel() {
        return LANGUAGES.getOrDefault(normalizeLang(lang), "한국어");
    }

    public String typeLabel() {
        return typeLabel != null ? typeLabel : DocType.label(type);
    }
}
