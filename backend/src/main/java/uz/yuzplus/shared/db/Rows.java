package uz.yuzplus.shared.db;

import java.sql.ResultSet;
import java.sql.SQLException;

/** JDBC qator yordamchilari. */
public final class Rows {

    private Rows() {}

    /**
     * KS5-2: miqdor ustunlari BIGINT — {@code (Integer) rs.getObject(..)} endi {@code Long} beradi. NULL boʻlsa — null,
     * {@code int} ga sigʻmasa — xato (jim kesilmaydi).
     */
    public static Integer intOrNull(ResultSet rs, String column) throws SQLException {
        long v = rs.getLong(column);
        return rs.wasNull() ? null : Math.toIntExact(v);
    }
}
