package dev.logcraft.domain;

import java.time.OffsetDateTime;

/** 보강 질문과 답 */
public class WorkItemNote {
    public Long id;
    public Long workItemId;
    public String question;
    public String answer;
    public OffsetDateTime createdAt;
    public OffsetDateTime answeredAt;
    /** '모름'으로 끝낸 때. 다시 묻지 않는다 */
    public OffsetDateTime dismissedAt;

    // 조회용 (질문 모아 답하기 화면)
    public String workItemTitle;
    public String repoName;
    public String workItemStatus;

    public boolean isAnswered() {
        return answer != null && !answer.isBlank();
    }

    /** 아직 답을 기다리는 질문인지 */
    public boolean isOpen() {
        return !isAnswered() && dismissedAt == null;
    }
}
