package dev.logcraft.domain;

/** 작업에 묶이지 않아 문서에 들어갈 수 없는 커밋 수 */
public class LooseCommits {
    /** 아직 분석하지 않았거나 분석에 실패한 것 */
    public long notAnalyzed;
    /** 분석했지만 아직 작업으로 묶지 않은 것 */
    public long notGrouped;
    /** 오타·문구 수정처럼 기록할 일이 아니라고 본 것 */
    public long minor;
}
