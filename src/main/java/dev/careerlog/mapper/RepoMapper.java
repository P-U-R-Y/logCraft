package dev.careerlog.mapper;

import dev.careerlog.domain.Repo;
import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface RepoMapper {

    @Select("""
            SELECT r.*,
                   (SELECT count(*) FROM commit_log c WHERE c.repository_id = r.id) AS commit_count,
                   (SELECT count(*) FROM commit_log c WHERE c.repository_id = r.id
                      AND c.summary_status IN ('PENDING','FAILED')) AS pending_count
              FROM repository r
             ORDER BY r.active DESC, r.name
            """)
    List<Repo> findAll();

    @Select("SELECT * FROM repository WHERE active = TRUE ORDER BY id")
    List<Repo> findActive();

    @Select("SELECT * FROM repository WHERE id = #{id}")
    Repo find(long id);

    @Insert("""
            INSERT INTO repository (name, local_path, project_name, client_name, export_name, my_role,
                                    period_start, period_end, backfill_from)
            VALUES (#{name}, #{localPath}, #{projectName}, #{clientName}, #{exportName}, #{myRole},
                    #{periodStart}, #{periodEnd}, #{backfillFrom})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
    void insert(Repo repo);

    @Update("""
            UPDATE repository
               SET name = #{name}, project_name = #{projectName}, client_name = #{clientName},
                   export_name = #{exportName}, my_role = #{myRole}, period_start = #{periodStart},
                   period_end = #{periodEnd}, backfill_from = #{backfillFrom}, active = #{active}
             WHERE id = #{id}
            """)
    void update(Repo repo);

    @Update("UPDATE repository SET last_scanned_hash = #{hash}, last_scanned_at = CURRENT_TIMESTAMP WHERE id = #{id}")
    void markScanned(@Param("id") long id, @Param("hash") String hash);

    @Update("UPDATE repository SET hook_installed = #{installed} WHERE id = #{id}")
    void setHookInstalled(@Param("id") long id, @Param("installed") boolean installed);

    @Update("UPDATE repository SET active = #{active} WHERE id = #{id}")
    void setActive(@Param("id") long id, @Param("active") boolean active);

    @Delete("DELETE FROM repository WHERE id = #{id}")
    void delete(long id);
}
