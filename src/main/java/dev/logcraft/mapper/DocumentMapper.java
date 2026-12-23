package dev.logcraft.mapper;

import dev.logcraft.domain.Document;
import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface DocumentMapper {

    @Insert("""
            INSERT INTO document (type, type_label, target_role, period_from, period_to, title, content_md, model, prompt_version, lang)
            VALUES (#{type}, #{typeLabel}, #{targetRole}, #{periodFrom}, #{periodTo}, #{title}, #{contentMd}, #{model}, #{promptVersion}, #{lang})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
    void insert(Document d);

    @Insert("MERGE INTO document_source (document_id, work_item_id) KEY (document_id, work_item_id) VALUES (#{documentId}, #{workItemId})")
    void insertSource(@Param("documentId") long documentId, @Param("workItemId") long workItemId);

    @Select("SELECT count(*) FROM document")
    long count();

    @Select("SELECT * FROM document ORDER BY created_at DESC")
    List<Document> findAll();

    @Select("SELECT * FROM document ORDER BY created_at DESC, id DESC LIMIT #{limit} OFFSET #{offset}")
    List<Document> findPage(@Param("limit") int limit, @Param("offset") int offset);

    @Select("SELECT * FROM document WHERE id = #{id}")
    Document find(long id);

    @Select("SELECT work_item_id FROM document_source WHERE document_id = #{id}")
    List<Long> sourceIds(long id);

    /** 종류별 문서, 최신순 (내보내기에서 기간별 최신 하나만 고른다) */
    @Select("SELECT * FROM document WHERE type = #{type} ORDER BY created_at DESC")
    List<Document> findByType(String type);

    @Update("UPDATE document SET title = #{title}, content_md = #{contentMd} WHERE id = #{id}")
    void update(Document d);

    @Update("UPDATE document SET exportable = #{exportable} WHERE id = #{id}")
    void setExportable(@Param("id") long id, @Param("exportable") boolean exportable);

    /** 같은 파일로 나가는(종류·기간·언어가 같은) 다른 문서의 내보내기 표시를 끈다. @return 끈 문서 수 */
    @Update("""
            UPDATE document n SET exportable = FALSE
             WHERE n.id <> #{id} AND n.exportable
               AND EXISTS (SELECT 1 FROM document d
                            WHERE d.id = #{id} AND d.type = n.type AND d.lang = n.lang
                              AND d.period_from IS NOT DISTINCT FROM n.period_from
                              AND d.period_to IS NOT DISTINCT FROM n.period_to)
            """)
    int clearExportableTwins(long id);

    @Delete("DELETE FROM document WHERE id = #{id}")
    void delete(long id);
}
