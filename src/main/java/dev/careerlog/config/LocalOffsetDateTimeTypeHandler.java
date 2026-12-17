package dev.careerlog.config;

import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedTypes;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneId;

/** DB에서 읽은 시각을 이 PC의 시간대로 맞춰, 날짜 계산과 화면 표시가 어긋나지 않게 한다. */
@MappedTypes(OffsetDateTime.class)
public class LocalOffsetDateTimeTypeHandler extends BaseTypeHandler<OffsetDateTime> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, OffsetDateTime v, JdbcType t) throws SQLException {
        ps.setObject(i, v);
    }

    @Override
    public OffsetDateTime getNullableResult(ResultSet rs, String col) throws SQLException {
        return local(rs.getObject(col, OffsetDateTime.class));
    }

    @Override
    public OffsetDateTime getNullableResult(ResultSet rs, int idx) throws SQLException {
        return local(rs.getObject(idx, OffsetDateTime.class));
    }

    @Override
    public OffsetDateTime getNullableResult(CallableStatement cs, int idx) throws SQLException {
        return local(cs.getObject(idx, OffsetDateTime.class));
    }

    private static OffsetDateTime local(OffsetDateTime t) {
        return t == null ? null : t.atZoneSameInstant(ZoneId.systemDefault()).toOffsetDateTime();
    }
}
