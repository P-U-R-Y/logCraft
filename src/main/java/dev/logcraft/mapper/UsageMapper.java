package dev.logcraft.mapper;

import dev.logcraft.domain.LlmCall;
import org.apache.ibatis.annotations.*;

import java.time.OffsetDateTime;
import java.util.List;

@Mapper
public interface UsageMapper {

    @Select("SELECT count(*) > 0 FROM llm_usage WHERE success = TRUE")
    boolean anySuccess();

    @Insert("""
            INSERT INTO llm_usage (task, engine, model, automatic, success, input_tokens, output_tokens,
                                   cache_creation_tokens, cache_read_tokens, cost_usd, duration_ms, error)
            VALUES (#{task}, #{engine}, #{model}, #{automatic}, #{success}, #{inputTokens}, #{outputTokens},
                    #{cacheCreationTokens}, #{cacheReadTokens}, #{costUsd}, #{durationMs}, #{error})
            """)
    void insert(LlmCall c);

    @Select("SELECT * FROM llm_usage WHERE created_at >= #{since} ORDER BY created_at")
    List<LlmCall> since(OffsetDateTime since);

    @Select("SELECT * FROM llm_usage ORDER BY id DESC LIMIT #{limit} OFFSET #{offset}")
    List<LlmCall> recent(@Param("limit") int limit, @Param("offset") int offset);

    @Select("SELECT count(*) FROM llm_usage")
    long count();

    /** 오늘 자동으로 부른 커밋 분석 횟수 (한도 계산용, 실패 포함: 실패해도 사용량은 쓸 수 있으므로) */
    @Select("SELECT count(*) FROM llm_usage WHERE automatic = TRUE AND created_at >= #{since}")
    int automaticCallsSince(OffsetDateTime since);

    @Select("SELECT setting_value FROM app_setting WHERE setting_key = #{name}")
    String getSetting(String name);

    @Insert("MERGE INTO app_setting (setting_key, setting_value) KEY (setting_key) VALUES (#{name}, #{value})")
    void setSetting(@Param("name") String name, @Param("value") String value);
}
