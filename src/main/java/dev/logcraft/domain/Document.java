package dev.logcraft.domain;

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

    public String typeLabel() {
        return typeLabel != null ? typeLabel : DocType.label(type);
    }
}
