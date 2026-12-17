package dev.careerlog.mapper;

import dev.careerlog.domain.AssistantMessage;
import dev.careerlog.domain.ExportLog;
import dev.careerlog.domain.MaskRule;
import org.apache.ibatis.annotations.*;

import java.util.List;

/** 작성자 이메일, 정제 규칙, 내보내기 기록, 비서 대화 */
@Mapper
public interface SettingsMapper {

    // --- 본인 커밋 판별용 이메일
    @Select("SELECT email FROM author_identity ORDER BY email")
    List<String> authorEmails();

    @Insert("MERGE INTO author_identity (email) KEY (email) VALUES (LOWER(#{email}))")
    void addAuthorEmail(String email);

    @Delete("DELETE FROM author_identity WHERE email = lower(#{email})")
    void removeAuthorEmail(String email);

    // --- 정제 규칙
    @Select("SELECT * FROM mask_rule ORDER BY id")
    List<MaskRule> maskRules();

    @Insert("INSERT INTO mask_rule (pattern, replacement, is_regex) VALUES (#{pattern}, #{replacement}, #{isRegex})")
    void addMaskRule(MaskRule r);

    @Delete("DELETE FROM mask_rule WHERE id = #{id}")
    void removeMaskRule(long id);

    // --- 내보내기 기록
    @Insert("INSERT INTO export_log (git_commit_hash, files, status, message) VALUES (#{gitCommitHash}, #{files}, #{status}, #{message})")
    void addExportLog(ExportLog log);

    @Select("SELECT * FROM export_log ORDER BY exported_at DESC LIMIT 20")
    List<ExportLog> recentExports();

    // --- AI 비서 대화
    @Insert("INSERT INTO assistant_message (role, content) VALUES (#{role}, #{content})")
    void addMessage(@Param("role") String role, @Param("content") String content);

    @Select("SELECT * FROM (SELECT * FROM assistant_message ORDER BY id DESC LIMIT #{limit}) t ORDER BY id")
    List<AssistantMessage> recentMessages(int limit);

    @Delete("DELETE FROM assistant_message")
    void clearMessages();
}
