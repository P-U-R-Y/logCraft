package dev.logcraft.mapper;

import java.util.Collection;
import dev.logcraft.domain.WorkItem;
import org.apache.ibatis.annotations.*;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

@Mapper
public interface WorkItemMapper {

    String COLUMNS = " " + """
            w.*, r.name AS repo_name, r.export_name AS export_name,
            (SELECT count(*) FROM commit_log c WHERE c.work_item_id = w.id) AS commit_count,
            (SELECT count(*) FROM commit_log c WHERE c.work_item_id = w.id
               AND c.summary_status = 'SUPERSEDED') AS replaced_commits,
            (SELECT count(*) FROM work_item_note n WHERE n.work_item_id = w.id
               AND (n.answer IS NULL OR n.answer = '') AND n.dismissed_at IS NULL) AS open_questions
            """;

    @Insert("""
            INSERT INTO work_item (repository_id, title, status, tech_stack)
            VALUES (#{repositoryId}, #{title}, 'DRAFT', '[]')
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
    void insert(WorkItem w);

    @Select("SELECT " + COLUMNS + " FROM work_item w JOIN repository r ON r.id = w.repository_id WHERE w.id = #{id}")
    WorkItem find(long id);

    @Select("""
            <script>
            SELECT """ + COLUMNS + """
              FROM work_item w JOIN repository r ON r.id = w.repository_id
             WHERE 1 = 1
             <if test="repoId != null"> AND w.repository_id = #{repoId}</if>
             <if test="status != null and status != ''"> AND w.status = #{status}</if>
             ORDER BY w.ended_at DESC NULLS LAST, w.id DESC
            </script>
            """)
    List<WorkItem> list(@Param("repoId") Long repoId, @Param("status") String status);

    @Select("""
            <script>
            SELECT """ + COLUMNS + """
              FROM work_item w JOIN repository r ON r.id = w.repository_id
             WHERE 1 = 1
             <if test="repoId != null"> AND w.repository_id = #{repoId}</if>
             <if test="status != null and status != ''"> AND w.status = #{status}</if>
             <if test="q != null"> AND LOWER(w.title) LIKE #{q}</if>
             ORDER BY w.ended_at DESC NULLS LAST, w.id DESC
             LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<WorkItem> listPage(@Param("repoId") Long repoId, @Param("status") String status, @Param("q") String q,
                            @Param("limit") int limit, @Param("offset") int offset);

    @Select("""
            <script>
            SELECT count(*) FROM work_item w WHERE 1 = 1
             <if test="repoId != null"> AND w.repository_id = #{repoId}</if>
             <if test="status != null and status != ''"> AND w.status = #{status}</if>
             <if test="q != null"> AND LOWER(w.title) LIKE #{q}</if>
            </script>
            """)
    long count(@Param("repoId") Long repoId, @Param("status") String status, @Param("q") String q);

    default long count(Long repoId, String status) {
        return count(repoId, status, null);
    }

    /** 초안과 지금 보는 작업의 번호 (목록과 같은 순서) */
    @Select("SELECT id FROM work_item WHERE status = 'DRAFT' OR id = #{current} ORDER BY ended_at DESC NULLS LAST, id DESC")
    List<Long> draftOrder(long current);

    /** 기간과 겹치는 작업 */
    @Select("""
            <script>
            SELECT """ + COLUMNS + """
              FROM work_item w JOIN repository r ON r.id = w.repository_id
             WHERE 1 = 1
             <if test="from != null"> AND w.ended_at &gt;= #{from}</if>
             <if test="to != null"> AND w.started_at &lt; DATEADD(DAY, 1, CAST(#{to} AS DATE))</if>
             <if test="confirmedOnly"> AND w.status = 'CONFIRMED'</if>
             <if test="resumeOnly"> AND w.resume_candidate = TRUE</if>
             ORDER BY w.started_at
            </script>
            """)
    List<WorkItem> findInPeriod(@Param("from") LocalDate from, @Param("to") LocalDate to,
                                @Param("confirmedOnly") boolean confirmedOnly, @Param("resumeOnly") boolean resumeOnly);

    @Select("SELECT " + COLUMNS + """
              FROM work_item w JOIN repository r ON r.id = w.repository_id
             WHERE w.exportable = TRUE AND w.status = 'CONFIRMED'
             ORDER BY r.export_name, w.started_at
            """)
    List<WorkItem> findExportable();

    /** 새 커밋을 이어 넣어도 되는 작업: 손대지 않은 초안이면서 최근 것 */
    @Select("SELECT " + COLUMNS + """
              FROM work_item w JOIN repository r ON r.id = w.repository_id
             WHERE w.repository_id = #{repoId} AND w.status = 'DRAFT' AND w.user_edited = FALSE AND w.ended_at >= #{since}
             ORDER BY w.ended_at DESC LIMIT 20
            """)
    List<WorkItem> findOpenDrafts(@Param("repoId") long repoId, @Param("since") OffsetDateTime since);

    /** 묶기만 하고 요약하지 못한 초안 (한도·연결 문제로 중간에 멈춘 것) */
    @Select("""
            SELECT w.id FROM work_item w JOIN repository r ON r.id = w.repository_id
             WHERE r.active AND w.status = 'DRAFT' AND w.user_edited = FALSE AND w.model IS NULL ORDER BY w.id LIMIT 20
            """)
    List<Long> findUnsummarized();

    @Update("""
            UPDATE work_item
               SET problem = #{problem}, solution = #{solution}, result = #{result},
                   tech_stack = #{techStack}, impact = #{impact},
                   ai_problem = #{problem}, ai_solution = #{solution}, ai_result = #{result},
                   ai_at = CURRENT_TIMESTAMP, reviewed_at = NULL,
                   model = #{model}, prompt_version = #{promptVersion}, updated_at = CURRENT_TIMESTAMP
             WHERE id = #{id}
            """)
    void updateSummary(WorkItem w);

    @Update("""
            UPDATE work_item
               SET title = #{title}, problem = #{problem}, solution = #{solution}, result = #{result},
                   tech_stack = #{techStack}, impact = #{impact},
                   resume_candidate = #{resumeCandidate}, exportable = #{exportable}, updated_at = CURRENT_TIMESTAMP
             WHERE id = #{id}
            """)
    void updateEditable(WorkItem w);

    /** 확정하기 전에 지금의 AI 글을 열어 봤다 (다시 요약하면 새 글이므로 처음부터) */
    @Update("UPDATE work_item SET reviewed_at = CURRENT_TIMESTAMP WHERE id = #{id} AND status = 'DRAFT' AND ai_at IS NOT NULL AND reviewed_at IS NULL")
    void markReviewed(long id);

    /** 사용자가 고쳤다는 표시 (AI 요약은 표시하지 않는다) */
    @Update("UPDATE work_item SET user_edited = TRUE WHERE id = #{id}")
    void markEdited(long id);

    /** 지우면 다시 만들 수 없는 것이 있는 작업인지: 확정·직접 고침·표시, 답한 질문과 메모, 문서의 근거 */
    @Select("""
            SELECT count(*) > 0 FROM work_item w
             WHERE w.id = #{id}
               AND (w.user_edited OR w.exportable OR w.status = 'CONFIRMED'
                    OR EXISTS (SELECT 1 FROM work_item_note n WHERE n.work_item_id = w.id AND n.answer <> '')
                    OR EXISTS (SELECT 1 FROM document_source s WHERE s.work_item_id = w.id))
            """)
    boolean hasUserWork(long id);

    @Update("UPDATE work_item SET status = #{status}, user_edited = TRUE, updated_at = CURRENT_TIMESTAMP WHERE id = #{id}")
    void setStatus(@Param("id") long id, @Param("status") String status);

    @Update("""
            UPDATE work_item w
               SET started_at = (SELECT min(committed_at) FROM commit_log c WHERE c.work_item_id = w.id),
                   ended_at   = (SELECT max(committed_at) FROM commit_log c WHERE c.work_item_id = w.id)
             WHERE w.id = #{id}
            """)
    void recomputePeriod(long id);

    @Update("""
            <script>
            UPDATE work_item SET ${column} = #{value}, user_edited = TRUE, updated_at = CURRENT_TIMESTAMP
             WHERE id IN <foreach item="i" collection="ids" open="(" separator="," close=")">#{i}</foreach>
            </script>
            """)
    int setFlag(@Param("column") String column, @Param("value") Object value, @Param("ids") Collection<Long> ids);

    @Delete("DELETE FROM work_item WHERE id = #{id}")
    void delete(long id);
}
