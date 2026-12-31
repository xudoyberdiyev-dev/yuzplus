package uz.yuzplus.notification;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * YAI — AI yordamchi (PLAN → YAI). Xodim dastur boʻyicha savol beradi; javob faqat bizning qoʻllanmalardan, faqat matn, hech narsa
 * oʻzgartirilmaydi. Kalitlar: {@code new_features} + {@code ai_assistant}. Savol yashiriladi ({@link AssistantPii}) — bazaga ham, AI’ga
 * ham faqat yashirilgan matn. Cheklovlar: xodimga daqiqasiga {@value #PER_MINUTE} va kuniga N, kompaniyaga oyiga M, barcha
 * kompaniyalarga kuniga K (server xotirasida). Urinish AI chaqiruvidan OLDIN yoziladi va hisoblanadi.
 */
@Service
class Assistant {

    static final int PER_MINUTE = 3;
    static final int MAX_QUESTION = 500;
    static final int MAX_STORED_QUESTION = 1000;
    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    private static final Pattern ID_SEGMENT = Pattern.compile("/(?:\\d+|[0-9a-fA-F\\-]{16,})(?=/|$)");

    record Answer(long id, boolean answered, String text, String source, int remainingToday) {}

    record QuestionStat(String question, long count, long unanswered, long notHelpful, Instant lastAsked) {}

    private record Role(String code, String name) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Features features;
    private final AssistantManuals manuals;
    private final AssistantProvider provider;
    private final int perDay;
    private final int companyPerMonth;
    private final int globalPerDay;
    private final int companyPerDay;
    private final Object globalLock = new Object();
    private LocalDate globalDay;
    private int globalCount;

    Assistant(JdbcClient jdbc, TransactionTemplate tx, Features features, AssistantManuals manuals, AssistantProvider provider,
            @Value("${yuzplus.assistant.per-day:20}") int perDay, @Value("${yuzplus.assistant.company-per-month:1000}") int companyPerMonth,
            @Value("${yuzplus.assistant.global-per-day:3000}") int globalPerDay,
            @Value("${yuzplus.assistant.company-per-day:300}") int companyPerDay) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.features = features;
        this.manuals = manuals;
        this.provider = provider;
        this.perDay = perDay;
        this.companyPerMonth = companyPerMonth;
        this.globalPerDay = globalPerDay;
        this.companyPerDay = companyPerDay;
    }

    /** Kalitlar: «Yangi imkoniyatlar» va «AI yordamchi» ikkalasi yoqilgan boʻlishi shart (aks holda 403). */
    void requireOn() {
        features.require(Feature.NEW_FEATURES);
        if (!features.isOn(Feature.AI_ASSISTANT)) {
            throw YuzplusException.forbidden("assistant.off");
        }
    }

    Answer ask(Actor actor, String rawQuestion, String rawPage) {
        requireOn();
        // NFKC (yashirishda) matnni uzaytirishi mumkin — ustun chegarasi (1000) ichida qolsin
        String question = ProblemReports.cut(
                AssistantPii.mask(ProblemReports.clean(rawQuestion == null ? "" : rawQuestion.replace('\n', ' '))).strip(), MAX_STORED_QUESTION);
        if (question.isEmpty()) {
            throw YuzplusException.badRequest("assistant.questionEmpty");
        }
        String path = pagePath(rawPage);
        Role role = role(actor.employeeId());
        long companyId = TenantContext.effective().companyId();
        long[] reserved = tx.execute(s -> {
            int mine = reserve(companyId, actor.employeeId());
            long id = jdbc.sql("""
                    INSERT INTO assistant_question (employee_id, branch_id, role_code, page, question, source)
                    VALUES (:e, :b, :r, :p, :q, 'pending') RETURNING id""")
                    .param("e", actor.employeeId()).param("b", actor.branchId()).param("r", role.code()).param("p", path).param("q", question)
                    .query(Long.class).single();
            return new long[] {id, mine};
        });
        long id = reserved[0];
        int remaining = Math.max(0, perDay - (int) reserved[1] - 1);

        String language = language();
        AssistantManual manual = manuals.forLanguage(language);
        List<AssistantManual.Hit> hits = manual.search(role.code(), path, question, 4);
        AssistantProvider.Reply reply;
        String source;
        if (hits.isEmpty()) {
            // Qoʻllanmada mos parcha yoʻq — AI chaqirilmaydi (toʻqimaydi, xarajat yoʻq)
            reply = AssistantProvider.Reply.unknown();
            source = "none";
        } else if (!globalAcquire(LocalDate.now(TASHKENT))) {
            // Barcha kompaniyalar boʻyicha kunlik ulush tugadi — AI chaqirilmaydi; savol javobsiz yopiladi
            finish(id, false, "none", AssistantProvider.Reply.unknown());
            throw new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "assistant.globalLimit");
        } else {
            try {
                // Soʻrov ham try ichida yasaladi — istalgan istisnoda kunlik ulush qaytariladi (globalRelease)
                var request = new AssistantProvider.Request(question, role.name(), manual.pageName(role.code(), path), language, hits,
                        manual.pages(role.code()));
                reply = provider.ask(request);
            } catch (RuntimeException e) {
                reply = AssistantProvider.Reply.error();
            }
            if (reply.kind() == AssistantProvider.Kind.ERROR) {
                globalRelease();
            }
            source = reply.kind() == AssistantProvider.Kind.ERROR ? "error" : provider.source();
        }
        boolean answered = reply.kind() == AssistantProvider.Kind.ANSWER;
        finish(id, answered, source, reply);
        if (reply.kind() == AssistantProvider.Kind.ERROR) {
            throw new YuzplusException(HttpStatus.SERVICE_UNAVAILABLE, "assistant.unavailable");
        }
        return new Answer(id, answered, answered ? reply.text() : null, answered ? source : "none", remaining);
    }

    private void finish(long id, boolean answered, String source, AssistantProvider.Reply reply) {
        tx.executeWithoutResult(s -> jdbc.sql("""
                UPDATE assistant_question SET answered = :a, source = :s, input_tokens = :i, output_tokens = :o, answered_at = now()
                WHERE id = :id""")
                .param("a", answered).param("s", source).param("i", reply.inputTokens()).param("o", reply.outputTokens()).param("id", id)
                .update());
    }

    /** «Yordam berdi» / «Yordam bermadi» — faqat oʻz savoli (boshqasiniki — 404). */
    void helpful(Actor actor, long id, boolean helpful) {
        requireOn();
        int n = jdbc.sql("UPDATE assistant_question SET helpful = :h WHERE id = :id AND employee_id = :e")
                .param("h", helpful).param("id", id).param("e", actor.employeeId()).update();
        if (n == 0) {
            throw YuzplusException.notFound("assistant.notFound");
        }
    }

    /** Egasi uchun: koʻp soʻralgan va javobsiz savollar (yashirilgan matn, katta-kichik harfsiz guruhlangan). */
    List<QuestionStat> stats(int days) {
        return jdbc.sql("""
                SELECT min(question) AS q, count(*) AS n, count(*) FILTER (WHERE NOT answered) AS unanswered,
                       count(*) FILTER (WHERE helpful = false) AS not_helpful, max(asked_at) AS last_at
                FROM assistant_question WHERE asked_at >= now() - make_interval(days => :d) AND source <> 'pending'
                GROUP BY lower(question) ORDER BY count(*) FILTER (WHERE NOT answered) DESC, count(*) DESC, max(asked_at) DESC LIMIT 100""")
                .param("d", days)
                .query((rs, i) -> new QuestionStat(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getTimestamp(5).toInstant()))
                .list();
    }

    /** Kompaniya boʻyicha tranzaksiya qulfi ostida cheklovlar; xodimning bugungi savollari sonini qaytaradi. */
    private int reserve(long companyId, long employeeId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext(:k))").param("k", "assistant:" + companyId).query((rs, n) -> 1).list();
        Map<String, Object> c = jdbc.sql("""
                SELECT count(*) FILTER (WHERE employee_id = :e AND asked_at >= (date_trunc('day', clock_timestamp() AT TIME ZONE 'Asia/Tashkent') AT TIME ZONE 'Asia/Tashkent')) AS mine,
                       count(*) FILTER (WHERE employee_id = :e AND asked_at > clock_timestamp() - interval '60 seconds') AS recent,
                       count(*) AS company,
                       count(*) FILTER (WHERE asked_at >= (date_trunc('day', clock_timestamp() AT TIME ZONE 'Asia/Tashkent') AT TIME ZONE 'Asia/Tashkent')) AS company_today
                FROM assistant_question
                WHERE asked_at >= (date_trunc('month', clock_timestamp() AT TIME ZONE 'Asia/Tashkent') AT TIME ZONE 'Asia/Tashkent')""")
                .param("e", employeeId)
                .query()
                .singleRow();
        int mine = ((Number) c.get("mine")).intValue();
        if (((Number) c.get("recent")).longValue() >= PER_MINUTE) {
            throw new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "assistant.tooFrequent");
        }
        if (mine >= perDay) {
            throw new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "assistant.dailyLimit", String.valueOf(perDay));
        }
        if (((Number) c.get("company")).longValue() >= companyPerMonth) {
            throw new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "assistant.monthlyLimit");
        }
        if (((Number) c.get("company_today")).longValue() >= companyPerDay) {
            throw new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "assistant.companyDailyLimit");
        }
        return mine;
    }

    /** Barcha kompaniyalar boʻyicha kunlik ulush — faqat AI haqiqatan chaqiriladigan savol uchun; xatoda {@link #globalRelease()}. */
    boolean globalAcquire(LocalDate today) {
        synchronized (globalLock) {
            if (!today.equals(globalDay)) {
                globalDay = today;
                globalCount = 0;
            }
            if (globalCount >= globalPerDay) {
                return false;
            }
            globalCount++;
            return true;
        }
    }

    void globalRelease() {
        synchronized (globalLock) {
            if (globalCount > 0) {
                globalCount--;
            }
        }
    }

    int globalUsed() {
        synchronized (globalLock) {
            return globalCount;
        }
    }

    private Role role(long employeeId) {
        return jdbc.sql("SELECT r.code, r.name FROM employee e JOIN role r ON r.id = e.role_id WHERE e.id = :e")
                .param("e", employeeId)
                .query((rs, n) -> new Role(rs.getString(1), rs.getString(2)))
                .optional()
                .orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    /** Sahifa yoʻli: soʻrov satri/# olib tashlanadi, raqamli va uzun id segmentlari «:id» (hujjat raqami AI’ga bormaydi). */
    static String pagePath(String raw) {
        String p = ProblemReports.cleanPage(raw);
        String prev;
        do {
            prev = p;
            p = ID_SEGMENT.matcher(p).replaceAll("/:id");
        } while (!p.equals(prev));
        // «/1» → «/:id» yoʻlni uzaytiradi — ustun chegarasidan oshmasin
        return p.length() > ProblemReports.MAX_PAGE ? p.substring(0, ProblemReports.MAX_PAGE) : p;
    }

    private static String language() {
        Locale l = LocaleContextHolder.getLocale();
        if ("ru".equals(l.getLanguage())) {
            return "ru";
        }
        return "Cyrl".equals(l.getScript()) ? "uz-Cyrl" : "uz-Latn";
    }
}
