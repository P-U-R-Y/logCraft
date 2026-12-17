package dev.careerlog.domain;

import java.time.OffsetDateTime;

/** 커밋 1건과 그 분석 결과 */
public class CommitLog {
    public String hash;
    public Long repositoryId;
    public OffsetDateTime committedAt;
    public String authorEmail;
    public String branch;
    public String message;
    /** JSON: [{path, insertions, deletions}] */
    public String files;
    public int insertions;
    public int deletions;
    public String summary;
    public String category;
    /** JSON 배열 */
    public String techTags;
    /** JSON 객체: problem, action, tech, result, missing, draft ... */
    public String analysis;
    public String resumeValue;
    public String draft;
    /** JSON 배열 */
    public String missing;
    public String summaryStatus;
    public int retryCount;
    public String errorMessage;
    public Long workItemId;
    public String model;
    public String promptVersion;
    public OffsetDateTime analyzedAt;

    // 조회용
    public String repoName;
    public String workItemTitle;

    public String shortHash() {
        return hash == null ? "" : hash.substring(0, Math.min(8, hash.length()));
    }

    public String firstLine() {
        if (message == null) return "";
        int i = message.indexOf('\n');
        return (i < 0 ? message : message.substring(0, i)).trim();
    }
}
