package dev.careerlog.domain;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/** 생성한 문서 (인사평가 / 이력서 / 경력기술서 / 포트폴리오) */
public class Document {
    public Long id;
    /** EVAL / RESUME / CAREER / PORTFOLIO */
    public String type;
    public String targetRole;
    public LocalDate periodFrom;
    public LocalDate periodTo;
    public String title;
    public String contentMd;
    public String model;
    public String promptVersion;
    public OffsetDateTime createdAt;

    public String typeLabel() {
        return DocType.label(type);
    }
}
