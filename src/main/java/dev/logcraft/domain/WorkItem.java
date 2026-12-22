package dev.logcraft.domain;

import java.time.OffsetDateTime;

/** 커밋을 묶은 작업 (보고·정리는 이 단위로 한다) */
public class WorkItem {
    public Long id;
    public Long repositoryId;
    public String title;
    public OffsetDateTime startedAt;
    public OffsetDateTime endedAt;
    public String problem;
    public String solution;
    public String result;
    /** JSON 배열 */
    public String techStack;
    /** 상 / 중 / 하 */
    public String impact;
    /** DRAFT / CONFIRMED */
    public String status;
    public boolean resumeCandidate;
    public boolean exportable;
    public String model;
    public String promptVersion;
    public OffsetDateTime createdAt;
    public OffsetDateTime updatedAt;

    // 조회용
    public String repoName;
    public String exportName;
    public Integer commitCount;
    public Integer openQuestions;
    /** 묶인 커밋 가운데 rebase·squash 병합 등으로 브랜치에서 사라진 것의 수 */
    public Integer replacedCommits;

    public boolean isConfirmed() {
        return Status.Work.CONFIRMED.equals(status);
    }
}
