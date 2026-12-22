package dev.logcraft.mapper;

import dev.logcraft.domain.EffectTrial;
import org.apache.ibatis.annotations.*;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/** 효과 측정에 쓰는 사실 기록. 계산과 제외 기준은 EffectService 에 있다. repos 가 비어 있으면 모든 저장소 */
@Mapper
public interface EffectMapper {

    String C_REPOS = "<if test=\"repos != null and !repos.isEmpty()\"> AND c.repository_id IN "
            + "<foreach item=\"r\" collection=\"repos\" open=\"(\" separator=\",\" close=\")\">#{r}</foreach></if>";
    String W_REPOS = "<if test=\"repos != null and !repos.isEmpty()\"> AND w.repository_id IN "
            + "<foreach item=\"r\" collection=\"repos\" open=\"(\" separator=\",\" close=\")\">#{r}</foreach></if>";
    String T_REPOS = "<if test=\"repos != null and !repos.isEmpty()\"> AND t.repository_id IN "
            + "<foreach item=\"r\" collection=\"repos\" open=\"(\" separator=\",\" close=\")\">#{r}</foreach></if>";

    class CommitRow {
        public OffsetDateTime gitCreatedAt;
        public OffsetDateTime firstAnalyzedAt;
        public Boolean firstAuto;
        public String resumeValue;
        public boolean replaced;
        public boolean confirmed;
        public boolean drafted;
    }

    /**
     * 저장소를 등록한 뒤에 생긴 커밋. 등록 전의 옛 커밋(한꺼번에 가져온 것)과, 분석 대상이 아니거나(SKIPPED)
     * 분석하기 전에 amend 등으로 없어진 커밋은 뺀다
     */
    @Select("<script>SELECT c.git_created_at, c.first_analyzed_at, c.first_auto, c.resume_value,"
            + " c.summary_status = 'SUPERSEDED' AS replaced, coalesce(w.status = 'CONFIRMED', FALSE) AS confirmed, coalesce(w.status = 'DRAFT', FALSE) AS drafted"
            + " FROM commit_log c JOIN repository r ON r.id = c.repository_id LEFT JOIN work_item w ON w.id = c.work_item_id"
            + " WHERE c.git_created_at &gt;= r.created_at AND c.summary_status &lt;&gt; 'SKIPPED'"
            + " AND (c.summary_status &lt;&gt; 'SUPERSEDED' OR c.first_analyzed_at IS NOT NULL)" + C_REPOS + "</script>")
    List<CommitRow> commits(@Param("repos") List<Long> repos);

    class ItemRow {
        public String problem;
        public String solution;
        public String result;
        public String aiProblem;
        public String aiSolution;
        public String aiResult;
        public OffsetDateTime reviewedAt;
        public String promptVersion;
    }

    /** 확정했고 AI 가 쓴 글이 기록돼 있는 작업 */
    @Select("<script>SELECT w.problem, w.solution, w.result, w.ai_problem, w.ai_solution, w.ai_result, w.reviewed_at, w.prompt_version FROM work_item w"
            + " WHERE w.status = 'CONFIRMED' AND w.ai_at IS NOT NULL" + W_REPOS + "</script>")
    List<ItemRow> confirmedItems(@Param("repos") List<Long> repos);

    /** 확정하지 않고 지운 AI 초안의 프롬프트 버전 */
    @Select("<script>SELECT coalesce(d.prompt_version, '-') FROM draft_removed d WHERE 1 = 1<if test=\"repos != null and !repos.isEmpty()\"> AND d.repository_id IN "
            + "<foreach item=\"r\" collection=\"repos\" open=\"(\" separator=\",\" close=\")\">#{r}</foreach></if></script>")
    List<String> removedDrafts(@Param("repos") List<Long> repos);

    @Insert("INSERT INTO draft_removed (repository_id, prompt_version) SELECT repository_id, prompt_version FROM work_item WHERE id = #{id} AND status = 'DRAFT' AND ai_at IS NOT NULL")
    int recordRemovedDraft(long id);

    // ------------------------------------------------------------ 켜져 있던 날
    class Days {
        public LocalDate since;
        public int days;
        public int opened;
        public long minutes;
    }

    @Select("SELECT min(run_date) AS since, count(*) AS days, count(CASE WHEN opened THEN 1 END) AS opened, coalesce(sum(minutes), 0) AS minutes FROM run_day")
    Days days();

    @Update("""
            MERGE INTO run_day t USING (VALUES (CAST(#{day} AS DATE), CAST(#{minutes} AS INT), CAST(#{opened} AS BOOLEAN))) s(d, m, o) ON t.run_date = s.d
            WHEN MATCHED THEN UPDATE SET minutes = t.minutes + s.m, opened = t.opened OR s.o
            WHEN NOT MATCHED THEN INSERT (run_date, minutes, opened) VALUES (s.d, s.m, s.o)
            """)
    void addRun(@Param("day") LocalDate day, @Param("minutes") int minutes, @Param("opened") boolean opened);

    // ------------------------------------------------------------ 연결 끊김
    @Insert("INSERT INTO llm_outage (started_at) SELECT CURRENT_TIMESTAMP WHERE NOT EXISTS (SELECT 1 FROM llm_outage WHERE ended_at IS NULL)")
    int openOutage();

    @Update("""
            UPDATE llm_outage SET ended_at = CURRENT_TIMESTAMP, automatic = #{automatic},
                   waiting = (SELECT count(*) FROM commit_log WHERE summary_status = 'PENDING')
             WHERE ended_at IS NULL
            """)
    int closeOutage(boolean automatic);

    class Outages {
        public int total;
        public int automatic;
        public int waiting;
    }

    @Select("SELECT count(ended_at) AS total, count(CASE WHEN automatic THEN 1 END) AS automatic, coalesce(sum(CASE WHEN automatic THEN waiting END), 0) AS waiting FROM llm_outage")
    Outages outages();

    // ------------------------------------------------------------ 시간 재기
    @Select("""
            <script>
            SELECT count(*) FROM commit_log WHERE summary_status NOT IN ('SKIPPED', 'SUPERSEDED')
               AND committed_at &gt;= #{from} AND committed_at &lt; DATEADD(DAY, 1, CAST(#{to} AS DATE))
             <if test="repoId != null"> AND repository_id = #{repoId}</if>
            </script>
            """)
    int commitsIn(@Param("repoId") Long repoId, @Param("from") LocalDate from, @Param("to") LocalDate to);

    /** 그 기간의 커밋 가운데 이미 확정한 작업에 든 것 (logCraft 로 할 일이 미리 끝나 있는 것) */
    @Select("""
            <script>
            SELECT count(*) FROM commit_log c JOIN work_item w ON w.id = c.work_item_id WHERE w.status = 'CONFIRMED' AND c.summary_status NOT IN ('SKIPPED', 'SUPERSEDED')
               AND c.committed_at &gt;= #{from} AND c.committed_at &lt; DATEADD(DAY, 1, CAST(#{to} AS DATE))
             <if test="repoId != null"> AND c.repository_id = #{repoId}</if>
            </script>
            """)
    int confirmedIn(@Param("repoId") Long repoId, @Param("from") LocalDate from, @Param("to") LocalDate to);

    @Insert("""
            INSERT INTO effect_trial (repository_id, period_from, period_to, commits, tool_first, manual_start, tool_start)
            VALUES (#{repositoryId}, #{periodFrom}, #{periodTo}, #{commits}, #{toolFirst},
                    CASE WHEN #{toolFirst} THEN NULL ELSE CURRENT_TIMESTAMP END, CASE WHEN #{toolFirst} THEN CURRENT_TIMESTAMP END)
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
    void insertTrial(EffectTrial t);

    @Select("<script>SELECT t.*, r.name AS repo_name FROM effect_trial t LEFT JOIN repository r ON r.id = t.repository_id WHERE 1 = 1" + T_REPOS + " ORDER BY t.id DESC</script>")
    List<EffectTrial> trials(@Param("repos") List<Long> repos);

    @Select("SELECT t.*, r.name AS repo_name FROM effect_trial t LEFT JOIN repository r ON r.id = t.repository_id WHERE t.id = #{id}")
    EffectTrial trial(long id);

    @Select("SELECT count(*) FROM effect_trial WHERE (manual_start IS NOT NULL AND manual_end IS NULL) OR (tool_start IS NOT NULL AND tool_end IS NULL)")
    int runningTrials();

    /** @param column manual_start / manual_end / tool_start / tool_end (EffectService 가 정한 값만) */
    @Update("UPDATE effect_trial SET ${column} = CURRENT_TIMESTAMP WHERE id = #{id} AND ${column} IS NULL")
    int stamp(@Param("id") long id, @Param("column") String column);

    /** @param column manual_start / tool_start */
    @Update("UPDATE effect_trial SET ${column} = NULL WHERE id = #{id}")
    void clear(@Param("id") long id, @Param("column") String column);

    @Delete("DELETE FROM effect_trial WHERE id = #{id}")
    void deleteTrial(long id);
}
