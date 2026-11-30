package uz.yuzplus;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Sinov rollari: tizim rolining nusxasi + qoʻshimcha ruxsatlar (idempotent). EQ2 dan keyin OPERATOR da hisobot
 * ({@code reports.*}) va referent narx ruxsati yoʻq — «faqat oʻz savdosi» kabi qoidalar shunday nusxa rol bilan sinaladi.
 */
public final class TestRoles {

    private TestRoles() {}

    /** OPERATOR + {@code reports.own} (oʻz buyurtmalari boʻyicha hisobot). */
    public static String operatorWithOwnReports(JdbcClient jdbc) {
        return copy(jdbc, "T_OPERATOR_OWN_REP", "OPERATOR", "reports.own");
    }

    /** OPERATOR + {@code prices.reference} (tannarxsiz referent narxlar). */
    public static String operatorWithReferencePrices(JdbcClient jdbc) {
        return copy(jdbc, "T_OPERATOR_REF", "OPERATOR", "prices.reference");
    }

    public static synchronized String copy(JdbcClient jdbc, String code, String base, String... extra) {
        jdbc.sql("""
                INSERT INTO role (code, name, scope, home_kind, copied_from)
                SELECT :c, 'Sinov ' || :c, scope, home_kind, id FROM role WHERE code = :base
                ON CONFLICT (code) DO NOTHING""")
                .param("c", code)
                .param("base", base)
                .update();
        jdbc.sql("""
                INSERT INTO role_permission (role_id, permission_key)
                SELECT t.id, rp.permission_key FROM role t, role_permission rp JOIN role b ON b.id = rp.role_id AND b.code = :base
                WHERE t.code = :c
                ON CONFLICT DO NOTHING""")
                .param("c", code)
                .param("base", base)
                .update();
        for (String p : extra) {
            jdbc.sql("INSERT INTO role_permission (role_id, permission_key) SELECT id, :p FROM role WHERE code = :c ON CONFLICT DO NOTHING")
                    .param("c", code)
                    .param("p", p)
                    .update();
        }
        return code;
    }
}
