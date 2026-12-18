package dev.logcraft.mapper;

import java.time.OffsetDateTime;
import dev.logcraft.domain.CommitLog;
import org.apache.ibatis.annotations.*;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;

@Mapper
public interface CommitMapper {

    /**
     * 새 커밋 등록. 같은 해시가 '대체됨'으로 남아 있으면(되돌린 rebase 등) 다시 분석 대기로 되살린다.
     * 스캔은 이미 살아 있는 커밋을 넘기지 않으므로 분석 결과를 덮어쓰지 않는다.
     */
    @Insert("""
            MERGE INTO commit_log
                (hash, repository_id, committed_at, author_email, branch, message,
                 files, insertions, deletions, summary_status, retry_count, error_message, work_item_id)
            KEY (hash)
            VALUES (#{hash}, #{repositoryId}, #{committedAt}, #{authorEmail}, #{branch}, #{message},
                    #{files}, #{insertions}, #{deletions}, #{summaryStatus}, 0, NULL, NULL)
            """)
    int insertIgnore(CommitLog c);

    /** 이 커밋들이 속한 작업 ID */
    @Select("""
            <script>
            SELECT DISTINCT work_item_id FROM commit_log
             WHERE work_item_id IS NOT NULL AND hash IN <foreach item="h" collection="hashes" open="(" separator="," close=")">#{h}</foreach>
            </script>
            """)
    List<Long> workItemsOf(@Param("hashes") Collection<String> hashes);

    @Select("SELECT count(*) FROM commit_log WHERE work_item_id = #{workItemId}")
    int countByWorkItem(long workItemId);

    @Select("SELECT hash, committed_at FROM commit_log WHERE repository_id = #{repoId} AND summary_status <> 'SUPERSEDED'")
    List<CommitLog> liveCommits(long repoId);

    @Update("""
            <script>
            UPDATE commit_log SET summary_status = 'SUPERSEDED', work_item_id = NULL
             WHERE hash IN <foreach item="h" collection="hashes" open="(" separator="," close=")">#{h}</foreach>
            </script>
            """)
    int markSuperseded(@Param("hashes") Collection<String> hashes);

    @Select("""
            SELECT c.*, r.name AS repo_name FROM commit_log c JOIN repository r ON r.id = c.repository_id
             WHERE c.summary_status = 'PENDING'
                OR (c.summary_status = 'FAILED' AND c.retry_count < #{maxRetry})
             ORDER BY c.committed_at
             LIMIT #{limit}
            """)
    List<CommitLog> findPending(@Param("limit") int limit, @Param("maxRetry") int maxRetry);

    @Update("""
            UPDATE commit_log
               SET summary = #{summary}, category = #{category}, tech_tags = #{techTags},
                   analysis = #{analysis}, resume_value = #{resumeValue}, draft = #{draft},
                   missing = #{missing}, summary_status = 'DONE', error_message = NULL,
                   model = #{model}, prompt_version = #{promptVersion}, analyzed_at = CURRENT_TIMESTAMP
             WHERE hash = #{hash}
            """)
    void updateAnalysis(CommitLog c);

    @Update("""
            UPDATE commit_log SET summary_status = 'FAILED', retry_count = retry_count + 1, error_message = #{error}
             WHERE hash = #{hash}
            """)
    void markFailed(@Param("hash") String hash, @Param("error") String error);

    @Update("UPDATE commit_log SET summary_status = 'PENDING', retry_count = 0, error_message = NULL WHERE hash = #{hash}")
    void resetToPending(String hash);

    @Update("UPDATE commit_log SET summary_status = 'PENDING', retry_count = 0, error_message = NULL WHERE summary_status = 'FAILED'")
    int resetAllFailed();

    @Select("SELECT count(*) FROM commit_log WHERE summary_status = 'DONE' AND COALESCE(prompt_version, '') <> #{version}")
    int countOldPrompt(String version);

    /** 지금과 다른 프롬프트 버전으로 분석된 커밋을 다시 분석 대기로 (작업 묶음은 그대로) */
    @Update("""
            UPDATE commit_log SET summary_status = 'PENDING', retry_count = 0, error_message = NULL
             WHERE summary_status = 'DONE' AND COALESCE(prompt_version, '') <> #{version}
            """)
    int resetOldPrompt(String version);

    /** 이 날짜 이전의 대기·실패 커밋을 '건너뜀'으로 (기록은 남겨서 다시 수집되지 않게) */
    @Update("""
            UPDATE commit_log SET summary_status = 'SKIPPED', error_message = '건너뜀: 날짜 기준'
             WHERE repository_id = #{repoId} AND summary_status IN ('PENDING', 'FAILED')
               AND committed_at < #{before}
            """)
    int skipPendingBefore(@Param("repoId") long repoId, @Param("before") OffsetDateTime before);

    /** 날짜 기준으로 건너뛴 커밋을 다시 대기로 */
    @Update("""
            UPDATE commit_log SET summary_status = 'PENDING', retry_count = 0, error_message = NULL
             WHERE repository_id = #{repoId} AND summary_status = 'SKIPPED' AND error_message = '건너뜀: 날짜 기준'
            """)
    int unskip(long repoId);

    @Select("SELECT count(*) FROM commit_log WHERE repository_id = #{repoId} AND summary_status = 'SKIPPED' AND error_message = '건너뜀: 날짜 기준'")
    int countSkippedByDate(long repoId);

    /** 커밋 탓이 아니라 LLM 설정 문제로 실패한 것들은 다시 대기로 (예전 버전이 남긴 실패 포함) */
    @Update("""
            UPDATE commit_log SET summary_status = 'PENDING', retry_count = 0, error_message = NULL
             WHERE summary_status = 'FAILED'
               AND (error_message LIKE 'claude 명령을 실행하지 못했습니다%'
                    OR error_message LIKE '%ANTHROPIC_API_KEY%'
                    OR error_message LIKE 'Ollama%연결%'
                    OR LOWER(error_message) LIKE '%login%'
                    OR LOWER(error_message) LIKE '%not signed in%')
            """)
    int resetEngineFailures();

    @Select("""
            SELECT c.*, r.name AS repo_name, w.title AS work_item_title
              FROM commit_log c
              JOIN repository r ON r.id = c.repository_id
              LEFT JOIN work_item w ON w.id = c.work_item_id
             WHERE c.hash = #{hash}
            """)
    CommitLog find(String hash);

    /** 타임라인 검색 조건 (목록과 개수 세기에 같이 쓴다) */
    String SEARCH_WHERE = """
             WHERE c.summary_status &lt;&gt; 'SUPERSEDED'
             <if test="repoId != null"> AND c.repository_id = #{repoId}</if>
             <if test="from != null"> AND c.committed_at &gt;= #{from}</if>
             <if test="to != null"> AND c.committed_at &lt; DATEADD(DAY, 1, CAST(#{to} AS DATE))</if>
             <if test="category != null and category != ''"> AND c.category = #{category}</if>
             <if test="resumeValue != null and resumeValue != ''"> AND c.resume_value = #{resumeValue}</if>
             <if test="status != null and status != ''"> AND c.summary_status = #{status}</if>
             <if test="q != null and q != ''">
               AND (LOWER(c.message) LIKE LOWER('%' || #{q} || '%') OR LOWER(c.summary) LIKE LOWER('%' || #{q} || '%'))
             </if>
            """;

    @Select("""
            <script>
            SELECT c.*, r.name AS repo_name, w.title AS work_item_title
              FROM commit_log c
              JOIN repository r ON r.id = c.repository_id
              LEFT JOIN work_item w ON w.id = c.work_item_id
            """ + SEARCH_WHERE + """
             ORDER BY c.committed_at DESC
             LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<CommitLog> search(@Param("repoId") Long repoId, @Param("from") LocalDate from, @Param("to") LocalDate to,
                           @Param("category") String category, @Param("resumeValue") String resumeValue,
                           @Param("status") String status, @Param("q") String q,
                           @Param("limit") int limit, @Param("offset") int offset);

    @Select("<script>SELECT count(*) FROM commit_log c" + SEARCH_WHERE + "</script>")
    long countSearch(@Param("repoId") Long repoId, @Param("from") LocalDate from, @Param("to") LocalDate to,
                     @Param("category") String category, @Param("resumeValue") String resumeValue,
                     @Param("status") String status, @Param("q") String q);

    @Select("""
            SELECT c.*, r.name AS repo_name FROM commit_log c JOIN repository r ON r.id = c.repository_id
             WHERE c.work_item_id = #{workItemId} ORDER BY c.committed_at
            """)
    List<CommitLog> findByWorkItem(long workItemId);

    /** 아직 작업에 묶이지 않은 분석 완료 커밋 ('대상 아님'은 제외) */
    @Select("""
            SELECT c.*, r.name AS repo_name FROM commit_log c JOIN repository r ON r.id = c.repository_id
             WHERE c.repository_id = #{repoId} AND c.summary_status = 'DONE' AND c.work_item_id IS NULL
               AND COALESCE(c.resume_value, '') <> '대상 아님'
             ORDER BY c.committed_at
            """)
    List<CommitLog> findUngrouped(long repoId);

    @Update("""
            <script>
            UPDATE commit_log SET work_item_id = #{workItemId}
             WHERE hash IN <foreach item="h" collection="hashes" open="(" separator="," close=")">#{h}</foreach>
            </script>
            """)
    int assign(@Param("hashes") Collection<String> hashes, @Param("workItemId") long workItemId);

    @Update("UPDATE commit_log SET work_item_id = NULL WHERE hash = #{hash}")
    void unassign(String hash);

    @Update("UPDATE commit_log SET work_item_id = #{to} WHERE work_item_id = #{from}")
    void moveWorkItem(@Param("from") long from, @Param("to") long to);

    @Select("SELECT summary_status AS status, count(*) AS cnt FROM commit_log GROUP BY summary_status")
    List<Map<String, Object>> countByStatus();

    /** 가장 최근에 분석을 마친 시각 (없으면 null) */
    @Select("SELECT MAX(analyzed_at) FROM commit_log")
    OffsetDateTime lastAnalyzedAt();

    @Select("""
            <script>
            SELECT c.*, r.name AS repo_name FROM commit_log c JOIN repository r ON r.id = c.repository_id
             WHERE c.summary_status = 'DONE' AND c.work_item_id IS NULL
             <if test="from != null"> AND c.committed_at &gt;= #{from}</if>
             <if test="to != null"> AND c.committed_at &lt; DATEADD(DAY, 1, CAST(#{to} AS DATE))</if>
             ORDER BY c.committed_at DESC LIMIT #{limit}
            </script>
            """)
    List<CommitLog> findUngroupedInPeriod(@Param("from") LocalDate from, @Param("to") LocalDate to,
                                          @Param("limit") int limit);
}
