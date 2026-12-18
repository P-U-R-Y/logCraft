package dev.logcraft.mapper;

import java.util.Collection;
import dev.logcraft.domain.WorkItem;
import org.apache.ibatis.annotations.*;

import java.time.LocalDate;
import java.util.List;

@Mapper
public interface WorkItemMapper {

    String COLUMNS = " " + """
            w.*, r.name AS repo_name, r.export_name AS export_name,
            (SELECT count(*) FROM commit_log c WHERE c.work_item_id = w.id) AS commit_count,
            (SELECT count(*) FROM work_item_note n WHERE n.work_item_id = w.id
               AND (n.answer IS NULL OR n.answer = '')) AS open_questions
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
             ORDER BY w.ended_at DESC NULLS LAST, w.id DESC
             LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<WorkItem> listPage(@Param("repoId") Long repoId, @Param("status") String status,
                            @Param("limit") int limit, @Param("offset") int offset);

    @Select("""
            <script>
            SELECT count(*) FROM work_item w WHERE 1 = 1
             <if test="repoId != null"> AND w.repository_id = #{repoId}</if>
             <if test="status != null and status != ''"> AND w.status = #{status}</if>
            </script>
            """)
    long count(@Param("repoId") Long repoId, @Param("status") String status);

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

    @Update("""
            UPDATE work_item
               SET problem = #{problem}, solution = #{solution}, result = #{result},
                   tech_stack = #{techStack}, impact = #{impact},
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

    @Update("UPDATE work_item SET status = #{status}, updated_at = CURRENT_TIMESTAMP WHERE id = #{id}")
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
            UPDATE work_item SET ${column} = #{value}, updated_at = CURRENT_TIMESTAMP
             WHERE id IN <foreach item="i" collection="ids" open="(" separator="," close=")">#{i}</foreach>
            </script>
            """)
    int setFlag(@Param("column") String column, @Param("value") Object value, @Param("ids") Collection<Long> ids);

    @Delete("DELETE FROM work_item WHERE id = #{id}")
    void delete(long id);
}
