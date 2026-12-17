package dev.logcraft.mapper;

import dev.logcraft.domain.DocTemplate;
import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface DocTemplateMapper {

    @Select("SELECT * FROM doc_template ORDER BY id")
    List<DocTemplate> findAll();

    @Select("SELECT * FROM doc_template WHERE id = #{id}")
    DocTemplate find(long id);

    @Insert("INSERT INTO doc_template (name, instruction, is_external) VALUES (#{name}, #{instruction}, #{isExternal})")
    @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
    void insert(DocTemplate t);

    @Update("UPDATE doc_template SET name = #{name}, instruction = #{instruction}, is_external = #{isExternal} WHERE id = #{id}")
    void update(DocTemplate t);

    @Delete("DELETE FROM doc_template WHERE id = #{id}")
    void delete(long id);
}
