package dev.logcraft.mapper;

import dev.logcraft.domain.Activity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.time.OffsetDateTime;

/** 활용 요약. 표마다 그 일이 일어난 시각으로 기간을 자른다 (커밋은 커밋한 시각, 작업·문서는 만든 시각, 질문은 답한 시각) */
@Mapper
public interface ActivityMapper {

    @Select("""
            SELECT (SELECT min(committed_at) FROM commit_log WHERE committed_at >= #{since}) AS first_commit,
                   (SELECT max(committed_at) FROM commit_log WHERE committed_at >= #{since}) AS last_commit,
                   (SELECT min(created_at) FROM commit_log) AS collecting_since,
                   (SELECT count(DISTINCT repository_id) FROM commit_log WHERE committed_at >= #{since}) AS repos,
                   (SELECT count(*) FROM commit_log WHERE committed_at >= #{since}) AS commits,
                   (SELECT count(*) FROM commit_log WHERE committed_at >= #{since} AND summary_status = 'DONE') AS analyzed,
                   (SELECT count(*) FROM work_item WHERE created_at >= #{since}) AS work_items,
                   (SELECT count(*) FROM work_item WHERE created_at >= #{since} AND status = 'CONFIRMED') AS confirmed,
                   (SELECT count(*) FROM work_item_note WHERE answered_at >= #{since}) AS answered,
                   (SELECT count(*) FROM document WHERE created_at >= #{since}) AS documents,
                   (SELECT count(*) FROM export_log WHERE exported_at >= #{since} AND status IN ('PUSHED', 'COMMITTED')) AS exports,
                   (SELECT count(*) FROM llm_usage WHERE created_at >= #{since} AND success = TRUE) AS llm_calls,
                   (SELECT coalesce(sum(input_tokens + output_tokens), 0) FROM llm_usage WHERE created_at >= #{since} AND success = TRUE) AS tokens,
                   (SELECT coalesce(sum(cost_usd), 0) FROM llm_usage WHERE created_at >= #{since}) AS cost_usd
            """)
    Activity since(OffsetDateTime since);
}
