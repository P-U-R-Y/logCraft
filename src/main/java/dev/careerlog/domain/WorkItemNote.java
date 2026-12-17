package dev.careerlog.domain;

import java.time.OffsetDateTime;

/** 보강 질문과 답 */
public class WorkItemNote {
    public Long id;
    public Long workItemId;
    public String question;
    public String answer;
    public OffsetDateTime createdAt;
    public OffsetDateTime answeredAt;

    // 조회용 (질문 모아 답하기 화면)
    public String workItemTitle;
    public String repoName;
    public String workItemStatus;

    public boolean isAnswered() {
        return answer != null && !answer.isBlank();
    }
}
