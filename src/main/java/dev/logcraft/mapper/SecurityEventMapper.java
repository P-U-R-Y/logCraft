package dev.logcraft.mapper;

import dev.logcraft.domain.SecurityEvent;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

@Mapper
public interface SecurityEventMapper {

    @Update("""
            UPDATE security_event
               SET event_count = event_count + #{n},
                   last_at = CASE WHEN #{at} > last_at THEN #{at} ELSE last_at END,
                   last_detail = CASE WHEN #{at} > last_at THEN #{detail} ELSE last_detail END
             WHERE event_day = #{day} AND kind = #{kind}
            """)
    int add(@Param("day") LocalDate day, @Param("kind") String kind, @Param("n") long n,
            @Param("at") OffsetDateTime at, @Param("detail") String detail);

    @Insert("INSERT INTO security_event (event_day, kind, event_count, last_at, last_detail) VALUES (#{day}, #{kind}, #{n}, #{at}, #{detail})")
    void insert(@Param("day") LocalDate day, @Param("kind") String kind, @Param("n") long n,
                @Param("at") OffsetDateTime at, @Param("detail") String detail);

    @Select("SELECT * FROM security_event WHERE event_day >= #{since} ORDER BY event_day DESC, kind")
    List<SecurityEvent> since(LocalDate since);

    @Delete("DELETE FROM security_event WHERE event_day < #{before}")
    int deleteBefore(LocalDate before);
}
