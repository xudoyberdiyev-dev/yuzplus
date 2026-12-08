package uz.yuzplus.identity.security;

import jakarta.servlet.http.HttpSession;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * XV-4: sessiyadagi rol ruxsatlari versiyasi ({@code role.perm_version}). Kirishda yoziladi — keyingi parallel soʻrovlar
 * atributni faqat yangilaydi (Spring Session JDBC da bir vaqtda yangi atribut qoʻshish to'qnashuvi boʻlmasin).
 */
@Component
public class SessionPermStamp {

    static final String ATTR = "yuzplus.permStamp";

    private final JdbcClient jdbc;

    SessionPermStamp(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Long> current(String roleCode) {
        return jdbc.sql("SELECT perm_version FROM role WHERE code = :c").param("c", roleCode).query(Long.class).optional();
    }

    /** Kirish paytida: joriy versiyani sessiyaga yozadi. */
    public void mark(HttpSession session, String roleCode) {
        current(roleCode).ifPresent(v -> session.setAttribute(ATTR, v));
    }
}
