package dev.careerlog.domain;

import java.time.OffsetDateTime;

/** AI 비서 대화 기록 */
public class AssistantMessage {
    public Long id;
    /** user / assistant */
    public String role;
    public String content;
    public OffsetDateTime createdAt;

    /** 화면용: 렌더링한 HTML */
    public String html;
}
