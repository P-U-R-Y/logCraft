package dev.logcraft.mapper;

import java.time.OffsetDateTime;
import dev.logcraft.domain.CommitLog;
import dev.logcraft.domain.LooseCommits;
import org.apache.ibatis.annotations.*;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Mapper
public interface CommitMapper {

    /**
     * 새 커밋 등록 ('대체됨'으로 남아 있던 해시는 revive 로 먼저 되살린다).
     * 이미 있는 해시는 어떤 경우에도 건드리지 않는다: 분석 결과와 작업 연결은 다시 만들 수 없다.
     */
    @Insert("""
            MERGE INTO commit_log t USING (SELECT CAST(#{hash} AS VARCHAR(64)) AS hash) s ON t.hash = s.hash
            WHEN NOT MATCHED THEN INSERT
                (hash, repository_id, committed_at, author_email, branch, message,
                 files, insertions, deletions, summary_status, git_created_at)
            VALUES (#{hash}, #{repositoryId}, #{committedAt}, #{authorEmail}, #{branch}, #{message},
                    #{files}, #{insertions}, #{deletions}, #{summaryStatus}, #{gitCreatedAt})
            """)
    int insertIgnore(CommitLog c);

    /**
     * '대체됨'이던 커밋이 다시 나타나면(브랜치를 되살림, rebase 취소) 되살린다.
     * 분석 결과와 작업 연결을 그대로 써서 LLM 을 다시 부르지 않는다. 다른 저장소에서 사라진 커밋이 여기에는
     * 남아 있으면 이 저장소로 옮겨 온다 (그쪽 작업에 묶여 있으면 그대로 둔다). @return 되살렸으면 1
     */
    @Update("""
            UPDATE commit_log
               SET summary_status = CASE WHEN analyzed_at IS NOT NULL THEN 'DONE' ELSE #{summaryStatus} END,
                   retry_count = 0, error_message = NULL, branch = #{branch}, repository_id = #{repositoryId}
             WHERE hash = #{hash} AND summary_status = 'SUPERSEDED' AND (repository_id = #{repositoryId} OR work_item_id IS NULL)
            """)
    int revive(CommitLog c);

    /** 이 커밋들 중 작업에 묶인 것 */
    @Select("""
            <script>
            SELECT * FROM commit_log
             WHERE work_item_id IS NOT NULL AND hash IN <foreach item="h" collection="hashes" open="(" separator="," close=")">#{h}</foreach>
             ORDER BY committed_at, hash
            </script>
            """)
    List<CommitLog> findLinked(@Param("hashes") Collection<String> hashes);

    /** 작성자와 작성 시각이 같고, 살아 있으며 아직 작업에 묶이지 않은 커밋 (amend·rebase 로 새 해시를 받은 커밋 찾기) */
    @Select("""
            SELECT * FROM commit_log
             WHERE repository_id = #{repoId} AND committed_at = #{at} AND author_email = #{email}
               AND summary_status <> 'SUPERSEDED' AND work_item_id IS NULL
            """)
    List<CommitLog> findUnlinkedByAuthorTime(@Param("repoId") long repoId, @Param("at") OffsetDateTime at,
                                             @Param("email") String email);

    @Select("SELECT count(*) FROM commit_log WHERE work_item_id = #{workItemId}")
    int countByWorkItem(long workItemId);

    @Select("SELECT hash, committed_at FROM commit_log WHERE repository_id = #{repoId} AND summary_status <> 'SUPERSEDED'")
    List<CommitLog> liveCommits(long repoId);

    /**
     * 다른 저장소의 기록으로 둘 커밋. 같은 저장소를 두 폴더에 받아 둘 다 등록하면 같은 해시가 양쪽에 있는데,
     * 먼저 기록한 쪽에 둔다 (서로 가져오면 스캔할 때마다 작업 연결이 끊기고 다시 분석한다)
     */
    @Select("""
            SELECT hash FROM commit_log
             WHERE repository_id <> #{repoId} AND (summary_status <> 'SUPERSEDED' OR work_item_id IS NOT NULL)
            """)
    Set<String> recordedElsewhere(long repoId);

    /** 작업 연결은 그대로 둔다 (이을지 끊을지는 CommitReplacement 가 정한다) */
    @Update("""
            <script>
            UPDATE commit_log SET summary_status = 'SUPERSEDED'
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
                   model = #{model}, prompt_version = #{promptVersion}, analyzed_at = CURRENT_TIMESTAMP,
                   first_analyzed_at = COALESCE(first_analyzed_at, CURRENT_TIMESTAMP), first_auto = COALESCE(first_auto, #{firstAuto})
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

    /** 자동 재시도까지 모두 실패해 사람이 볼 때까지 멈춘 커밋 수 */
    @Select("SELECT count(*) FROM commit_log WHERE summary_status = 'FAILED' AND retry_count >= #{maxRetry}")
    int countGivenUp(int maxRetry);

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
                    OR LOWER(error_message) LIKE '%not signed in%'
                    OR LOWER(error_message) LIKE '%connection error%'
                    OR LOWER(error_message) LIKE '%unable to connect%'
                    OR LOWER(error_message) LIKE '%enotfound%'
                    OR LOWER(error_message) LIKE '%econnre%'
                    OR LOWER(error_message) LIKE '%etimedout%'
                    OR LOWER(error_message) LIKE '%overloaded%')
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
             ORDER BY c.committed_at DESC, c.hash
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

    /** 살아 있는 커밋이 하나라도 있는 작업에서 '대체됨' 커밋의 연결을 끊는다 */
    @Update("""
            UPDATE commit_log SET work_item_id = NULL
             WHERE work_item_id = #{workItemId} AND summary_status = 'SUPERSEDED'
               AND EXISTS (SELECT 1 FROM commit_log l WHERE l.work_item_id = #{workItemId} AND l.summary_status <> 'SUPERSEDED')
            """)
    int unlinkReplacedIfLive(long workItemId);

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

    /** 문서에 들어갈 수 없는 커밋이 왜 그런지 세어 본다 (작업에 묶인 커밋은 문서 쪽에서 센다) */
    @Select("""
            <script>
            SELECT COALESCE(SUM(CASE WHEN c.summary_status IN ('PENDING', 'FAILED') THEN 1 ELSE 0 END), 0) AS not_analyzed,
                   COALESCE(SUM(CASE WHEN c.summary_status = 'DONE' AND COALESCE(c.resume_value, '') &lt;&gt; '대상 아님' THEN 1 ELSE 0 END), 0) AS not_grouped,
                   COALESCE(SUM(CASE WHEN c.summary_status = 'DONE' AND c.resume_value = '대상 아님' THEN 1 ELSE 0 END), 0) AS minor
              FROM commit_log c
             WHERE c.work_item_id IS NULL
             <if test="from != null"> AND c.committed_at &gt;= #{from}</if>
             <if test="to != null"> AND c.committed_at &lt; DATEADD(DAY, 1, CAST(#{to} AS DATE))</if>
            </script>
            """)
    LooseCommits countLoose(@Param("from") LocalDate from, @Param("to") LocalDate to);
}
