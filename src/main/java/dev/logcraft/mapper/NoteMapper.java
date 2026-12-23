package dev.logcraft.mapper;

import dev.logcraft.domain.WorkItemNote;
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
             WHERE (n.answer IS NULL OR n.answer = '') AND n.dismissed_at IS NULL
             ORDER BY w.ended_at DESC NULLS LAST, w.id, n.id
            """)
    List<WorkItemNote> findOpen();

    /** 답할 질문이 남은 작업 (최근 작업부터) */
    @Select("""
            SELECT w.id FROM work_item w WHERE EXISTS (SELECT 1 FROM work_item_note n WHERE n.work_item_id = w.id
               AND (n.answer IS NULL OR n.answer = '') AND n.dismissed_at IS NULL)
             ORDER BY w.ended_at DESC NULLS LAST, w.id LIMIT #{limit} OFFSET #{offset}
            """)
    List<Long> itemsWithOpen(@Param("limit") int limit, @Param("offset") int offset);

    @Select("SELECT count(DISTINCT n.work_item_id) FROM work_item_note n WHERE (n.answer IS NULL OR n.answer = '') AND n.dismissed_at IS NULL")
    long countItemsWithOpen();

    @Update("UPDATE work_item_note SET dismissed_at = CURRENT_TIMESTAMP WHERE id = #{id} AND (answer IS NULL OR answer = '')")
    int dismiss(long id);

    @Update("UPDATE work_item_note SET answer = #{answer}, answered_at = CURRENT_TIMESTAMP, dismissed_at = NULL WHERE id = #{id}")
    void answer(@Param("id") long id, @Param("answer") String answer);

    @Delete("DELETE FROM work_item_note WHERE id = #{id}")
    void delete(long id);

    @Update("UPDATE work_item_note SET work_item_id = #{to} WHERE work_item_id = #{from}")
    void move(@Param("from") long from, @Param("to") long to);
}
