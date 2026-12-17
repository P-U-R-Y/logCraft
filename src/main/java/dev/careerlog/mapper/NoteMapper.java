package dev.careerlog.mapper;

import dev.careerlog.domain.WorkItemNote;
import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface NoteMapper {

    @Select("SELECT * FROM work_item_note WHERE work_item_id = #{workItemId} ORDER BY id")
    List<WorkItemNote> findByWorkItem(long workItemId);

    @Insert("INSERT INTO work_item_note (work_item_id, question, answer, answered_at) VALUES (#{workItemId}, #{question}, #{answer}, CASE WHEN CAST(#{answer} AS VARCHAR) IS NULL THEN NULL ELSE CURRENT_TIMESTAMP END)")
    @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
    void insert(WorkItemNote n);

    /** 아직 답하지 않은 보강 질문 전체 (작업별로 모아서) */
    @Select("""
            SELECT n.*, w.title AS work_item_title, r.name AS repo_name, w.status AS work_item_status
              FROM work_item_note n
              JOIN work_item w ON w.id = n.work_item_id
              JOIN repository r ON r.id = w.repository_id
             WHERE n.answer IS NULL OR n.answer = ''
             ORDER BY w.ended_at DESC NULLS LAST, w.id, n.id
            """)
    List<WorkItemNote> findOpen();

    @Update("UPDATE work_item_note SET answer = #{answer}, answered_at = CURRENT_TIMESTAMP WHERE id = #{id}")
    void answer(@Param("id") long id, @Param("answer") String answer);

    @Delete("DELETE FROM work_item_note WHERE id = #{id}")
    void delete(long id);

    @Update("UPDATE work_item_note SET work_item_id = #{to} WHERE work_item_id = #{from}")
    void move(@Param("from") long from, @Param("to") long to);
}
