package uz.yuzplus.identity.security;

import jakarta.servlet.http.HttpSession;

/**
 * XV-4: brauzer seansining «yoshi» — mutlaq muddat ({@code sessionMaxHours}) shu boʻyicha hisoblanadi. Kompaniya almashtirishda
 * yangi seans ochiladi; oldingi seans yoshi yangisiga atribut sifatida meros oʻtadi — muddat dastlabki kirishdan hisoblanadi.
 */
public final class SessionAge {

    /** Oldingi seans(lar)dan meros yosh, millisekund ({@link Long}). */
    public static final String ATTR = "yuzplus.inheritedAgeMs";

    private SessionAge() {}

    /** Seansning umumiy yoshi: oʻz yoshi + meros. */
    public static long ageMs(HttpSession session, long nowMs) {
        long own = Math.max(0, nowMs - session.getCreationTime());
        return own + inherited(session);
    }

    /** Yangi seansga oldingi seans yoshini oʻtkazadi. */
    public static void inherit(HttpSession to, long ageMs) {
        if (ageMs > 0) {
            to.setAttribute(ATTR, ageMs);
        }
    }

    private static long inherited(HttpSession session) {
        return session.getAttribute(ATTR) instanceof Long l && l > 0 ? l : 0L;
    }
}
