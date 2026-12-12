package com.cognition.est.app.db;

import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.SqlParameterValue;

/** JDBC values that are portable across H2 and PostgreSQL. */
public final class JdbcValues {
    private JdbcValues() {}

    public static OffsetDateTime timestamp(Instant value) {
        return value == null ? null : value.atOffset(ZoneOffset.UTC);
    }

    public static SqlParameterValue json(String value) {
        return new SqlParameterValue(Types.OTHER, value);
    }
}
