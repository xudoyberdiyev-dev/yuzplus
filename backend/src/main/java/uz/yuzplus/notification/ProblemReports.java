package uz.yuzplus.notification;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.SystemErrors;
import uz.yuzplus.shared.error.SystemErrors.TelegramDelivery;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * TK-14 «Muammo yuborish»: xodim ekran rasmi (PNG/JPEG ≤ 2 MB, turi magic bytes boʻyicha), sahifa va izoh → tizim Telegram
 * chatiga (egasi). Xodim, rol, filial va kompaniya — sessiyadan (klientdan olinmaydi). Cheklov: xodimga daqiqasiga
 * {@value #PER_MINUTE} ta va kuniga (Toshkent) {@value #PER_DAY} ta. Har yuborish audit jurnaliga yoziladi (rasmsiz).
 * Cheklovdan (429) yoki tekshiruvdan (400) oʻtmagan soʻrov audit jurnaliga yozilmaydi va Telegram'ga ketmaydi.
 * Telegram sozlanmagan yoki javob bermasa — xato emas: {@code delivered=false} qaytadi, frontend buni aniq aytadi.
 */
@Service
class ProblemReports {

    static final String ACTION = "feedback.problem";
    static final int MAX_BYTES = 2 * 1024 * 1024;
    static final int MAX_COMMENT = 500;
    static final int PER_MINUTE = 1;
    static final int PER_DAY = 20;
    static final int PER_COMPANY_DAY = 100;
    static final String ACTION_RESULT = "feedback.problemResult";
    private static final int MAX_PAGE = 200;
    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");
    private static final Pattern PAGE_UNSAFE = Pattern.compile("[^A-Za-z0-9/_\\-.~%]");
    /** Boshqaruv (\\p{Cc}, yangi qatordan tashqari), formatlash (\\p{Cf}: RLO, ZWJ …), qator/abzas ajratgichlari (U+2028/2029). */
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}&&[^\\n]]");
    private static final Pattern META_UNSAFE = Pattern.compile("[^A-Za-z0-9 ×x.,;()/_\\-+]");
    /** Boʻsh koʻrinadigan harflar (Hangul/Braille toʻldiruvchilari) — soxta boʻsh qator yasalmasin. */
    private static final Pattern BLANK_LETTERS = Pattern.compile("[\\u3164\\u115F\\u1160\\uFFA0\\u2800]");
    private static final Pattern SPACES = Pattern.compile("\\p{Zs}+");
    static final int GLOBAL_PER_MINUTE = 10;
    static final int GLOBAL_PER_DAY = 300;
    private final Object globalLock = new Object();
    private long globalMinute = -1;
    private int globalMinuteCount;
    private java.time.LocalDate globalDay;
    private int globalDayCount;

    record Submitted(boolean delivered) {}

    record Who(String fullName, String role, String branch, String company) {}

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final ProblemTelegram telegram;
    private final TransactionTemplate tx;

    ProblemReports(JdbcClient jdbc, AuditLog audit, ProblemTelegram telegram, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.telegram = telegram;
        this.tx = tx;
    }

    Submitted submit(Actor actor, byte[] image, String page, String comment, String screen, String userAgent) {
        if (image == null || image.length == 0 || image.length > MAX_BYTES) {
            throw YuzplusException.badRequest("feedback.fileSize", MAX_BYTES / (1024 * 1024));
        }
        String type = imageType(image);
        if (type == null) {
            throw YuzplusException.badRequest("feedback.fileType");
        }
        String text = cleanComment(comment);
        if (text.length() > MAX_COMMENT) {
            throw YuzplusException.badRequest("feedback.commentLength", MAX_COMMENT);
        }
        String path = cleanPage(page);
        long companyId = TenantContext.effective().companyId();
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("page", path);
        value.put("comment", text.isEmpty() ? null : text);
        value.put("bytes", image.length);
        // Cheklov va yozuv — bitta tranzaksiyada, kompaniya boʻyicha qulf bilan; yozuv Telegram'dan OLDIN (urinish ham hisoblanadi)
        tx.executeWithoutResult(s -> {
            reserve(companyId, actor.employeeId());
            audit.record(AuditEntry.of(ACTION, "feedback", null).change(null, value), actor);
        });
        Who who = who(actor.employeeId());
        String caption = caption(who, companyId, path, ZonedDateTime.now(TASHKENT), text, cleanMeta(screen, 40), cleanMeta(userAgent, 80));
        // Telegram tarmoq chaqiruvi tranzaksiyadan tashqarida (baza ulanishi band boʻlmasin); natija — alohida audit yozuvi
        TelegramDelivery delivery = telegram.send(image, type, caption);
        tx.executeWithoutResult(s -> audit.record(AuditEntry.of(ACTION_RESULT, "feedback", null).change(null, Map.of("delivery", delivery.name())), actor));
        return new Submitted(delivery == TelegramDelivery.SENT);
    }

    /** Kompaniya boʻyicha tranzaksiya qulfi ostida: daqiqalik (DB vaqti), xodimning va kompaniyaning kunlik chegaralari. */
    private void reserve(long companyId, long employeeId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext(:k))").param("k", ACTION + ":" + companyId).query((rs, n) -> 1).list();
        Map<String, Object> c = jdbc.sql("""
                SELECT count(*) FILTER (WHERE employee_id = :e) AS mine,
                       count(*) AS company,
                       count(*) FILTER (WHERE employee_id = :e AND occurred_at > clock_timestamp() - interval '60 seconds') AS recent
                FROM audit_log WHERE action = :a
                  AND occurred_at >= (date_trunc('day', clock_timestamp() AT TIME ZONE 'Asia/Tashkent') AT TIME ZONE 'Asia/Tashkent')""")
                .param("e", employeeId)
                .param("a", ACTION)
                .query()
                .singleRow();
        if (((Number) c.get("recent")).longValue() >= PER_MINUTE) {
            throw new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "feedback.tooFrequent");
        }
        if (((Number) c.get("mine")).longValue() >= PER_DAY) {
            throw new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "feedback.dailyLimit", PER_DAY);
        }
        if (((Number) c.get("company")).longValue() >= PER_COMPANY_DAY) {
            throw new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "feedback.companyDailyLimit", PER_COMPANY_DAY);
        }
        if (!globalAcquire(System.currentTimeMillis())) {
            throw new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "feedback.globalLimit");
        }
    }

    private Who who(long employeeId) {
        return jdbc.sql("""
                SELECT e.full_name, r.name AS role_name, b.name AS branch_name, (SELECT c.name FROM company c ORDER BY c.id LIMIT 1) AS company_name
                FROM employee e JOIN role r ON r.id = e.role_id LEFT JOIN branch b ON b.id = e.branch_id WHERE e.id = :e""")
                .param("e", employeeId)
                .query((rs, n) -> new Who(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)))
                .optional()
                .orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    /** PNG ({@code 89 50 4E 47 0D 0A 1A 0A}) yoki JPEG ({@code FF D8 FF}); boshqasi — null. Klient yuborgan Content-Type ga ishonilmaydi. */
    static String imageType(byte[] d) {
        if (d.length >= 8 && (d[0] & 0xFF) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G' && d[4] == '\r' && d[5] == '\n' && d[6] == 0x1A
                && d[7] == '\n') {
            return "image/png";
        }
        if (d.length >= 3 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8 && (d[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        return null;
    }

    /** Sahifa yoʻli: soʻrov satri va # olib tashlanadi (maxfiy parametrlar ketmasin), xavfli belgilar «_», ≤ 200. */
    static String cleanPage(String raw) {
        if (raw == null || raw.isBlank()) {
            return "/";
        }
        String s = raw.strip();
        int cut = s.length();
        for (char c : new char[] {'?', '#'}) {
            int i = s.indexOf(c);
            if (i >= 0 && i < cut) {
                cut = i;
            }
        }
        s = PAGE_UNSAFE.matcher(s.substring(0, cut)).replaceAll("_");
        if (!s.startsWith("/")) {
            s = "/" + s;
        }
        return s.length() > MAX_PAGE ? s.substring(0, MAX_PAGE) : s;
    }

    /** Izoh: boshqaruv belgilari (yangi qatordan tashqari) olib tashlanadi. */
    static String cleanComment(String raw) {
        return raw == null ? "" : clean(raw.replace("\r\n", "\n")).strip();
    }

    /** Boshqaruv/formatlash belgilari va boʻsh koʻrinadigan harflar oʻchiriladi, probellar ketma-ketligi — bitta probel. */
    static String clean(String s) {
        return SPACES.matcher(BLANK_LETTERS.matcher(CONTROL.matcher(s).replaceAll("")).replaceAll("")).replaceAll(" ");
    }

    /**
     * Barcha kompaniyalar uchun umumiy chegara (shu server nusxasi xotirasida; bitta nusxa ishlaydi): daqiqasiga
     * {@value #GLOBAL_PER_MINUTE}, kuniga (Toshkent) {@value #GLOBAL_PER_DAY} — egasining chati toʻlib ketmasin.
     */
    boolean globalAcquire(long nowMillis) {
        long minute = nowMillis / 60_000;
        java.time.LocalDate day = java.time.Instant.ofEpochMilli(nowMillis).atZone(TASHKENT).toLocalDate();
        synchronized (globalLock) {
            if (minute != globalMinute) {
                globalMinute = minute;
                globalMinuteCount = 0;
            }
            if (!day.equals(globalDay)) {
                globalDay = day;
                globalDayCount = 0;
            }
            if (globalMinuteCount >= GLOBAL_PER_MINUTE || globalDayCount >= GLOBAL_PER_DAY) {
                return false;
            }
            globalMinuteCount++;
            globalDayCount++;
            return true;
        }
    }

    static String cleanMeta(String raw, int max) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = META_UNSAFE.matcher(raw.strip()).replaceAll("");
        return s.isEmpty() ? null : s.length() > max ? s.substring(0, max) : s;
    }

    /** Telegram izohi (oddiy matn, parse_mode yoʻq): izoh oxirida — uzun boʻlsa faqat u kesiladi. */
    static String caption(Who who, long companyId, String page, ZonedDateTime at, String comment, String screen, String userAgent) {
        StringBuilder sb = new StringBuilder("🐞 100+: muammo xabari\n");
        sb.append("Xodim: ").append(oneLine(who.fullName())).append(" (").append(oneLine(who.role())).append(")\n");
        sb.append("Kompaniya: ").append(oneLine(who.company())).append(" [ID ").append(companyId).append("]\n");
        sb.append("Filial: ").append(who.branch() == null ? "—" : oneLine(who.branch())).append('\n');
        sb.append("Sahifa: ").append(page).append('\n');
        sb.append("Vaqt: ").append(TIME.format(at)).append(" (Toshkent)\n");
        if (screen != null) {
            sb.append("Ekran: ").append(screen).append('\n');
        }
        if (userAgent != null) {
            sb.append("Brauzer: ").append(userAgent).append('\n');
        }
        // Izohning har qatori «│ » bilan — foydalanuvchi soxta «Xodim:»/«Kompaniya:» qatorini yasay olmaydi
        sb.append("Izoh:");
        if (comment.isEmpty()) {
            sb.append(" —");
        } else {
            for (String line : comment.split("\n", -1)) {
                sb.append("\n│ ").append(line);
            }
        }
        return cut(sb.toString(), SystemErrors.CAPTION_MAX);
    }

    private static String oneLine(String s) {
        if (s == null || s.isBlank()) {
            return "—";
        }
        String v = clean(s.replace('\n', ' ')).strip();
        return v.length() > 100 ? v.substring(0, 100) : v;
    }

    static String cut(String s, int max) {
        if (s.length() <= max) {
            return s;
        }
        int end = max - 1;
        if (Character.isHighSurrogate(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(0, end) + "…";
    }
}
