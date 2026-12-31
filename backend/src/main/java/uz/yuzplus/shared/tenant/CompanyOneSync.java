package uz.yuzplus.shared.tenant;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 1-kompaniyani ({@code public}) platformada roʻyxatga olish va «100+ ID» hisoblar sinxroni (SA0-2, reja 2.4 «P4»).
 *
 * <p>Har ishga tushishda, bitta tranzaksiyada, takror ishlatilsa ham xavfsiz (idempotent). 1-kompaniya jadvallaridagi
 * qatorlar oʻzgartirilmaydi — faqat yangi {@code employee.account_id} ustuni toʻldiriladi. SA0-3 gacha manba — xodim
 * ({@code employee}): parol xeshi, holat, telefon hisobga koʻchiriladi; SA0-3 dan keyin kirish hisob orqali boʻladi.
 */
final class CompanyOneSync {

    private static final Logger log = LoggerFactory.getLogger(CompanyOneSync.class);

    /**
     * 1-kompaniyani roʻyxatga olish (faqat birinchi marta; keyin qator oʻzgarmaydi). {@code technical} — toza oʻrnatishda
     * (public da xodim ham, tashkilot ham yoʻq) va texnik rejim yoqilgan boʻlsa 1-kompaniya texnik joy deb belgilanadi (P28).
     */
    static String registerCompanyOne(boolean technicalOnFresh) {
        return """
                INSERT INTO platform.company (id, name, schema_name, industry, status, technical)
                SELECT 1, CASE WHEN x.t THEN 'Texnik' ELSE COALESCE((SELECT name FROM public.company ORDER BY id LIMIT 1), '100+') END,
                       'public', 'PHARMA', 'ACTIVE', x.t
                FROM (SELECT %s AND NOT EXISTS (SELECT 1 FROM public.employee) AND NOT EXISTS (SELECT 1 FROM public.company) AS t) x
                ON CONFLICT (id) DO NOTHING""".formatted(technicalOnFresh ? "true" : "false");
    }

    static final String[] STATEMENTS = {
        // 1-kompaniya — hozirgi production (nomi Tashkilot jadvalidan; soha — farmatsevtika); qator allaqachon bor boʻlsa — oʻzgarmaydi
        registerCompanyOne(false),
        // bogʻlanmagan xodimlar → hisob (login global noyob; band boʻlsa — bogʻlanmaydi, logda koʻrinadi)
        """
        WITH ins AS (
            INSERT INTO platform.account (login, phone, password_hash, must_change_password, last_login_at)
            SELECT e.login, e.phone, e.password_hash, e.must_change_password, e.last_login_at
            FROM public.employee e
            WHERE e.account_id IS NULL AND NOT EXISTS (SELECT 1 FROM platform.account a WHERE a.login = e.login)
            RETURNING id, login)
        UPDATE public.employee e SET account_id = ins.id FROM ins WHERE e.login = ins.login AND e.account_id IS NULL""",
        // xodim — manba (parol, telefon); holat (bloklash) — faqat aʼzolikda (xodim bloklansa — faqat shu kompaniyada)
        """
        UPDATE platform.account a
        SET password_hash = e.password_hash, must_change_password = e.must_change_password, phone = e.phone, updated_at = now()
        FROM public.employee e
        WHERE e.account_id = a.id
          AND (a.password_hash, a.must_change_password, COALESCE(a.phone, ''))
              IS DISTINCT FROM (e.password_hash, e.must_change_password, COALESCE(e.phone, ''))""",
        """
        INSERT INTO platform.membership (account_id, company_id, employee_id, status)
        SELECT e.account_id, 1, e.id, e.status FROM public.employee e WHERE e.account_id IS NOT NULL
        ON CONFLICT (account_id, company_id) DO UPDATE SET status = EXCLUDED.status
        WHERE platform.membership.status IS DISTINCT FROM EXCLUDED.status""",
        // yoʻnaltirishlar: faol mobil tokenlar va Telegram bogʻlanishlari
        """
        INSERT INTO platform.device_route (token_hash, company_id)
        SELECT t.token_hash, 1 FROM public.mobile_device_token t WHERE t.revoked_at IS NULL
        ON CONFLICT (token_hash) DO NOTHING""",
        """
        DELETE FROM platform.device_route r WHERE r.company_id = 1
          AND NOT EXISTS (SELECT 1 FROM public.mobile_device_token t WHERE t.token_hash = r.token_hash AND t.revoked_at IS NULL)""",
        """
        INSERT INTO platform.telegram_route (chat_id, company_id, employee_id)
        SELECT t.chat_id, 1, t.employee_id FROM public.employee_telegram t
        ON CONFLICT (chat_id, company_id) DO UPDATE SET employee_id = EXCLUDED.employee_id
        WHERE platform.telegram_route.employee_id <> EXCLUDED.employee_id""",
        """
        DELETE FROM platform.telegram_route r WHERE r.company_id = 1
          AND NOT EXISTS (SELECT 1 FROM public.employee_telegram t WHERE t.chat_id = r.chat_id)""",
    };

    private CompanyOneSync() {}

    static void run(DataSource ds) {
        run(ds, false);
    }

    /** @param technicalOnFresh toza oʻrnatishda 1-kompaniyani texnik deb roʻyxatga olish ({@code yuzplus.tenant.technical-company-one}) */
    static void run(DataSource ds, boolean technicalOnFresh) {
        try (Connection c = ds.getConnection()) {
            boolean auto = c.getAutoCommit();
            c.setAutoCommit(false);
            try (Statement st = c.createStatement()) {
                st.executeUpdate(registerCompanyOne(technicalOnFresh));
                for (String sql : STATEMENTS) {
                    st.executeUpdate(sql);
                }
                c.commit();
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(auto);
            }
            try (Statement st = c.createStatement();
                    var rs = st.executeQuery("SELECT count(*) FROM public.employee WHERE account_id IS NULL")) {
                rs.next();
                if (rs.getLong(1) > 0) {
                    log.warn("1-kompaniya: {} ta xodim «100+ ID» hisobiga bogʻlanmadi (login band)", rs.getLong(1));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("1-kompaniya platforma sinxroni bajarilmadi", e);
        }
    }
}
