package dev.careerlog.domain;

import java.time.OffsetDateTime;

/** 개인 저장소 내보내기 기록 */
public class ExportLog {
    public Long id;
    public OffsetDateTime exportedAt;
    public String gitCommitHash;
    /** JSON 배열 */
    public String files;
    /** PUSHED / COMMITTED / NO_CHANGE / FAILED */
    public String status;
    public String message;
}
