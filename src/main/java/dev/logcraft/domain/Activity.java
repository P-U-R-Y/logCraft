package dev.logcraft.domain;

import java.time.OffsetDateTime;

/** 활용 요약: 한 기간 동안 이 프로그램으로 모으고 정리한 양 */
public class Activity {
    /** 이 기간에 처음·마지막으로 모은 커밋의 시각 (커밋한 시각 기준) */
    public OffsetDateTime firstCommit;
    public OffsetDateTime lastCommit;
    /** 이 프로그램이 처음 커밋을 모은 날 (기간과 상관없이) */
    public OffsetDateTime collectingSince;
    public long repos;
    public long commits;
    public long analyzed;
    public long workItems;
    public long confirmed;
    public long answered;
    public long documents;
    public long exports;
    public long llmCalls;
    public long tokens;
    public double costUsd;
}
