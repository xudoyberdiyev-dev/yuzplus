package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.identity.company.MessageTemplate.Channel;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * SA4-1: platforma xabar shablonlari (docs/v2/SA4-reja.md; dizayn «Sozlamalar 12b» → Shablonlar). Koʻrish va tahrir — {@code settings.manage}
 * (Qoidalar: «Sozlamalar — faqat Egasi»). Yuborish bu qismda YOʻQ: SMS — provayder ulanmagan (egasi), Email — pochta xizmati tanlanmagan,
 * Telegram — mavjud bot; avtomatik yuborish {@code yuzplus.platform.messages.auto-send} standart oʻchiq (SA4-2 da ulanadi).
 */
@RestController
@RequestMapping("/api/platform/message-templates")
@Tag(name = "platform", description = "Super admin")
class PlatformMessageController {

    static final int SMS_MAX_PARTS = 10;

    /** Telegram tugmasi matni (belgi). */
    static final int BUTTON_TEXT_MAX = 40;

    record MessageChannelState(@Schema(allowableValues = {"EMAIL", "SMS", "TELEGRAM"}) String channel,
            @Schema(allowableValues = {"READY", "NOT_CONFIGURED", "NOT_CONNECTED"},
                    description = "READY — yuborishga tayyor; NOT_CONFIGURED — xizmat sozlanmagan (Email, Telegram tokeni); "
                            + "NOT_CONNECTED — provayder ulanmagan (SMS, egasi qarori)") String state) {}

    record MessageTemplateChannel(@Schema(allowableValues = {"EMAIL", "SMS", "TELEGRAM"}) String channel, boolean enabled) {}

    record MessageTemplateRow(String code, @Schema(allowableValues = {"BILLING", "TRIAL", "INVITES", "SUPPORT", "PLATFORM"}) String group,
            List<MessageTemplateChannel> channels,
            @Schema(description = "Kamida bitta matn standartdan farq qiladi") boolean custom,
            @Schema(nullable = true) Instant updatedAt, @Schema(nullable = true, description = "Oxirgi oʻzgartirgan login") String updatedBy) {}

    record MessageTemplateList(@Schema(description = "Avtomatik yuborish yoqilganmi (standart — yoʻq)") boolean autoSend,
            List<MessageChannelState> channelStates, List<MessageTemplateRow> templates) {}

    record MessageTemplateText(@Schema(allowableValues = {"EMAIL", "SMS", "TELEGRAM"}) String channel, boolean enabled,
            @Schema(description = "Matn standartdan farq qiladi") boolean custom,
            @Schema(nullable = true, description = "Faqat Email") String subjectLatn,
            @Schema(nullable = true, description = "Faqat Email") String subjectCyrl,
            @Schema(nullable = true, description = "Faqat Email") String subjectRu,
            String bodyLatn, String bodyCyrl, String bodyRu,
            @Schema(description = "Mavzuning uz-Cyrl matni lotinchadan avtomatik (alohida yozilmagan; Email boʻlmasa — doim true)")
            boolean subjectCyrlAuto,
            @Schema(description = "Matnning uz-Cyrl varianti lotinchadan avtomatik (alohida yozilmagan)") boolean bodyCyrlAuto,
            @Schema(nullable = true, description = "Faqat Telegram: xabar ostidagi tugma; null — tugmasiz") MessageButton button) {}

    record MessageButton(String textLatn, String textCyrl, String textRu,
            @Schema(description = "https://… yoki boshida …_havolasi oʻzgaruvchisi ({tolov_havolasi})") String url,
            @Schema(description = "uz-Cyrl matni lotinchadan avtomatik") boolean textCyrlAuto) {}

    record MessageButtonUpdate(@Size(max = BUTTON_TEXT_MAX) String textLatn,
            @Schema(nullable = true, description = "Boʻsh yoki null — lotinchadan avtomatik") @Size(max = BUTTON_TEXT_MAX) String textCyrl,
            @Size(max = BUTTON_TEXT_MAX) String textRu, @Size(max = 500) String url) {}

    record MessageTemplateDetail(String code, @Schema(allowableValues = {"BILLING", "TRIAL", "INVITES", "SUPPORT", "PLATFORM"}) String group,
            long version, @Schema(description = "Ruxsat etilgan oʻzgaruvchilar («kompaniya_nomi» …)") List<String> variables,
            @Schema(description = "Toʻlov shabloni — {tolov_havolasi} boʻlmasa ogohlantirish") boolean payment,
            @Schema(description = "Koʻrinish namunasi qiymatlari") Map<String, String> sample,
            List<MessageTemplateText> texts, @Schema(nullable = true) Instant updatedAt, @Schema(nullable = true) String updatedBy,
            @Schema(description = "Telegram tugmasi havolasida ruxsat etilgan xostlar («*.» bilan boshlansa — subdomenlari)") List<String> buttonHosts,
            @Schema(description = "Tugma havolasida ishlatish mumkin boʻlgan oʻzgaruvchilar") List<String> buttonVariables) {}

    record MessageTextUpdate(@NotBlank String channel, boolean enabled,
            @Schema(nullable = true, description = "Faqat Email (majburiy)") @Size(max = 200) String subjectLatn,
            @Schema(nullable = true, description = "Faqat Email; boʻsh — avtomatik") @Size(max = 200) String subjectCyrl,
            @Schema(nullable = true, description = "Faqat Email (majburiy)") @Size(max = 200) String subjectRu,
            @NotBlank @Size(max = 4000) String bodyLatn,
            @Schema(nullable = true, description = "Boʻsh yoki null — lotinchadan avtomatik") @Size(max = 4000) String bodyCyrl,
            @NotBlank @Size(max = 4000) String bodyRu,
            @Schema(nullable = true, description = "Faqat Telegram; null yoki hammasi boʻsh — tugmasiz") @Valid MessageButtonUpdate button) {}

    record MessageTemplateUpdate(@NotNull Long version, @NotEmpty List<@Valid MessageTextUpdate> texts) {}

    /** Bazadagi qator (standart va tahrirlangan matnlar). */
    record Row(Channel channel, boolean enabled, String defSubjectLatn, String defSubjectRu, String defBodyLatn, String defBodyRu,
            String subjectLatn, String subjectCyrl, String subjectRu, String bodyLatn, String bodyCyrl, String bodyRu,
            String buttonLatn, String buttonCyrl, String buttonRu, String buttonUrl) {

        Row(Channel channel, boolean enabled, String defSubjectLatn, String defSubjectRu, String defBodyLatn, String defBodyRu,
                String subjectLatn, String subjectCyrl, String subjectRu, String bodyLatn, String bodyCyrl, String bodyRu) {
            this(channel, enabled, defSubjectLatn, defSubjectRu, defBodyLatn, defBodyRu, subjectLatn, subjectCyrl, subjectRu, bodyLatn, bodyCyrl,
                    bodyRu, null, null, null, null);
        }

        boolean custom() {
            return subjectLatn != null || subjectCyrl != null || subjectRu != null || bodyLatn != null || bodyCyrl != null || bodyRu != null
                    || buttonUrl != null;
        }

        MessageButton button() {
            return buttonUrl == null ? null
                    : new MessageButton(buttonLatn, buttonCyrl != null ? buttonCyrl : MessageTexts.toCyrl(buttonLatn), buttonRu, buttonUrl,
                            buttonCyrl == null);
        }

        MessageTemplateText view() {
            String latn = bodyLatn != null ? bodyLatn : defBodyLatn;
            String sLatn = subjectLatn != null ? subjectLatn : defSubjectLatn;
            return new MessageTemplateText(channel.name(), enabled, custom(), sLatn,
                    subjectCyrl != null ? subjectCyrl : MessageTexts.toCyrl(sLatn),
                    subjectRu != null ? subjectRu : defSubjectRu, latn,
                    bodyCyrl != null ? bodyCyrl : MessageTexts.toCyrl(latn), bodyRu != null ? bodyRu : defBodyRu,
                    subjectCyrl == null, bodyCyrl == null, button());
        }
    }

    private static final String ROW_SQL = """
            SELECT channel, enabled, default_subject_latn, default_subject_ru, default_body_latn, default_body_ru,
                   subject_latn, subject_cyrl, subject_ru, body_latn, body_cyrl, body_ru,
                   button_text_latn, button_text_cyrl, button_text_ru, button_url
            FROM platform.message_template_text WHERE template_code = :c ORDER BY channel""";

    private final PlatformAdmins admins;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final PlatformMailer mailer;
    private final PlatformTelegram telegram;
    private final PlatformMessages messages;
    private final uz.yuzplus.shared.web.RateLimits limits;

    PlatformMessageController(PlatformAdmins admins, JdbcClient jdbc, TransactionTemplate tx, PlatformMailer mailer, PlatformTelegram telegram,
            PlatformMessages messages, uz.yuzplus.shared.web.RateLimits limits) {
        this.admins = admins;
        this.jdbc = jdbc;
        this.tx = tx;
        this.mailer = mailer;
        this.telegram = telegram;
        this.messages = messages;
        this.limits = limits;
    }

    private static Row row(ResultSet rs, int n) throws SQLException {
        return new Row(Channel.valueOf(rs.getString(1)), rs.getBoolean(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
                rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10), rs.getString(11), rs.getString(12), rs.getString(13),
                rs.getString(14), rs.getString(15), rs.getString(16));
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    @GetMapping
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA4: xabar shablonlari", description = "Guruhlar, kanallar (yoqilgani), oxirgi oʻzgarish; kanal holatlari "
            + "(SMS — provayder ulanmagan, Email — sozlanmagan, Telegram — bot tokeni boʻyicha) va avtomatik yuborish (standart oʻchiq).")
    MessageTemplateList messageTemplates() {
        record Head(String code, String group, Instant at, String by) {}
        record Ch(String code, String channel, boolean enabled, boolean custom) {}
        return TenantContext.callPlatform(() -> {
            List<Head> heads = jdbc.sql("""
                            SELECT t.code, t.group_code, t.updated_at, a.login FROM platform.message_template t
                            LEFT JOIN platform.account a ON a.id = t.updated_by ORDER BY t.sort_order, t.code""")
                    .query((rs, n) -> new Head(rs.getString(1), rs.getString(2), instant(rs.getTimestamp(3)), rs.getString(4))).list();
            List<Ch> chs = jdbc.sql("""
                            SELECT template_code, channel, enabled, num_nonnulls(subject_latn, subject_cyrl, subject_ru, body_latn, body_cyrl, body_ru) > 0
                            FROM platform.message_template_text ORDER BY template_code, channel""")
                    .query((rs, n) -> new Ch(rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getBoolean(4))).list();
            List<MessageTemplateRow> rows = new ArrayList<>();
            for (Head h : heads) {
                if (MessageTemplate.of(h.code()).isEmpty()) {
                    continue; // kodda yoʻq (eski) shablon koʻrsatilmaydi
                }
                List<MessageTemplateChannel> list = new ArrayList<>();
                boolean custom = false;
                for (Ch c : chs) {
                    if (c.code().equals(h.code())) {
                        list.add(new MessageTemplateChannel(c.channel(), c.enabled()));
                        custom |= c.custom();
                    }
                }
                rows.add(new MessageTemplateRow(h.code(), h.group(), list, custom, h.at(), h.by()));
            }
            return new MessageTemplateList(messages.autoSend(), channelStates(), rows);
        });
    }

    List<MessageChannelState> channelStates() {
        return List.of(new MessageChannelState(Channel.EMAIL.name(), mailer.configured() ? "READY" : "NOT_CONFIGURED"),
                new MessageChannelState(Channel.SMS.name(), "NOT_CONNECTED"),
                new MessageChannelState(Channel.TELEGRAM.name(), telegram.configured() ? "READY" : "NOT_CONFIGURED"));
    }

    @GetMapping("/{code}")
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA4: shablon", description = "Kanal boʻyicha matnlar (uz-Latn, uz-Cyrl, ru; Email — mavzu bilan), oʻzgaruvchilar va namuna.")
    MessageTemplateDetail messageTemplate(@PathVariable String code) {
        MessageTemplate template = template(code);
        return TenantContext.callPlatform(() -> detail(template));
    }

    private MessageTemplateDetail detail(MessageTemplate template) {
        record Head(String group, long version, Instant at, String by) {}
        Head h = jdbc.sql("""
                        SELECT t.group_code, t.version, t.updated_at, a.login FROM platform.message_template t
                        LEFT JOIN platform.account a ON a.id = t.updated_by WHERE t.code = :c""")
                .param("c", template.name())
                .query((rs, n) -> new Head(rs.getString(1), rs.getLong(2), instant(rs.getTimestamp(3)), rs.getString(4)))
                .optional().orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        List<MessageTemplateText> texts = jdbc.sql(ROW_SQL).param("c", template.name()).query(PlatformMessageController::row).list()
                .stream().map(Row::view).toList();
        Map<String, String> sample = new TreeMap<>();
        for (String v : template.variables) {
            sample.put(v, MessageTemplate.SAMPLE.getOrDefault(v, v));
        }
        return new MessageTemplateDetail(template.name(), h.group(), h.version(), template.variables, template.payment, sample, texts,
                h.at(), h.by(), messages.links().hosts(), buttonVariables(template));
    }

    @PutMapping("/{code}")
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA4: shablonni saqlash", description = "Barcha kanallar bir soʻrovda; kamida bittasi yoqilgan. Roʻyxatda yoʻq oʻzgaruvchi — 400. "
            + "Standart bilan bir xil matn — standart sifatida saqlanadi; uz-Cyrl boʻsh — lotinchadan avtomatik. Eski versiya — 409. Auditga yoziladi.")
    MessageTemplateDetail updateMessageTemplate(@PathVariable String code, @Valid @RequestBody MessageTemplateUpdate body, HttpServletRequest request) {
        MessageTemplate template = template(code);
        long me = admins.currentAccountId();
        return TenantContext.callPlatform(() -> tx.execute(st -> {
            long version = jdbc.sql("SELECT version FROM platform.message_template WHERE code = :c FOR UPDATE")
                    .param("c", template.name()).query(Long.class).optional()
                    .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
            if (version != body.version()) {
                throw YuzplusException.conflict("msgTemplate.stale");
            }
            Map<Channel, Row> rows = new LinkedHashMap<>();
            for (Row r : jdbc.sql(ROW_SQL).param("c", template.name()).query(PlatformMessageController::row).list()) {
                rows.put(r.channel(), r);
            }
            Map<Channel, MessageTextUpdate> given = new LinkedHashMap<>();
            for (MessageTextUpdate t : body.texts()) {
                Channel ch = channel(t.channel());
                if (ch == null || !rows.containsKey(ch) || given.put(ch, t) != null) {
                    throw YuzplusException.badRequest("msgTemplate.channelUnknown", t.channel());
                }
            }
            if (!given.keySet().equals(rows.keySet())) {
                throw YuzplusException.badRequest("msgTemplate.channelUnknown", String.join(", ", missing(rows.keySet(), given.keySet())));
            }
            if (given.values().stream().noneMatch(MessageTextUpdate::enabled)) {
                throw YuzplusException.badRequest("msgTemplate.noChannel");
            }
            List<String> enabled = new ArrayList<>();
            List<String> changed = new ArrayList<>();
            Map<String, String> buttonUrls = new LinkedHashMap<>();
            for (Map.Entry<Channel, MessageTextUpdate> e : given.entrySet()) {
                Channel ch = e.getKey();
                MessageTextUpdate t = e.getValue();
                Row r = rows.get(ch);
                validate(template, ch, t, messages.links());
                boolean email = ch == Channel.EMAIL;
                String latn = t.bodyLatn().strip();
                String sLatn = email ? t.subjectLatn().strip() : null;
                Button button = ch == Channel.TELEGRAM ? button(t.button(), messages.links()) : null;
                String change = changes(r, t, latn, sLatn);
                if (!Objects.equals(button, Button.of(r))) {
                    change = change.isEmpty() ? "button" : change + ",button";
                }
                String urlBefore = r.buttonUrl();
                String urlAfter = button == null ? null : button.url();
                if (!Objects.equals(urlBefore, urlAfter)) {
                    // tugma faqat Telegram’da — auditga eski va yangi havola (boʻsh — tugmasiz)
                    buttonUrls.put("buttonUrlBefore", urlBefore == null ? "" : urlBefore);
                    buttonUrls.put("buttonUrlAfter", urlAfter == null ? "" : urlAfter);
                }
                if (!change.isEmpty()) {
                    changed.add(ch.name() + ":" + change);
                }
                jdbc.sql("""
                                UPDATE platform.message_template_text
                                SET enabled = :en, subject_latn = :sl, subject_cyrl = :sc, subject_ru = :sr,
                                    body_latn = :bl, body_cyrl = :bc, body_ru = :br,
                                    button_text_latn = :btl, button_text_cyrl = :btc, button_text_ru = :btr, button_url = :btu
                                WHERE template_code = :c AND channel = :ch""")
                        .param("en", t.enabled())
                        .param("sl", email ? ownOrNull(sLatn, r.defSubjectLatn()) : null)
                        .param("sc", email ? ownOrNull(blankToNull(t.subjectCyrl()), MessageTexts.toCyrl(sLatn)) : null)
                        .param("sr", email ? ownOrNull(t.subjectRu().strip(), r.defSubjectRu()) : null)
                        .param("bl", ownOrNull(latn, r.defBodyLatn()))
                        .param("bc", ownOrNull(blankToNull(t.bodyCyrl()), MessageTexts.toCyrl(latn)))
                        .param("br", ownOrNull(t.bodyRu().strip(), r.defBodyRu()))
                        .param("btl", button == null ? null : button.latn())
                        .param("btc", button == null ? null : button.cyrl())
                        .param("btr", button == null ? null : button.ru()).param("btu", button == null ? null : button.url())
                        .param("c", template.name()).param("ch", ch.name()).update();
                if (t.enabled()) {
                    enabled.add(ch.name());
                }
            }
            jdbc.sql("UPDATE platform.message_template SET version = version + 1, updated_at = now(), updated_by = :a WHERE code = :c")
                    .param("a", me).param("c", template.name()).update();
            Map<String, String> details = new LinkedHashMap<>();
            details.put("template", template.name());
            details.put("enabled", String.join(",", enabled));
            details.put("changed", String.join(";", changed));
            details.putAll(buttonUrls);
            admins.audit(me, "platform.templateUpdate", null, details, request.getRemoteAddr());
            return detail(template);
        }));
    }

    @PostMapping("/{code}/reset")
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA4: standart matnga qaytarish", description = "Barcha kanal va tillardagi tahrirlar oʻchadi; kanallar yoqilgani saqlanadi. Eski versiya — 409. Auditga yoziladi.")
    MessageTemplateDetail resetMessageTemplate(@PathVariable String code,
            @Parameter(description = "Ekrandagi versiya; eski boʻlsa — 409") @RequestParam long version, HttpServletRequest request) {
        MessageTemplate template = template(code);
        long me = admins.currentAccountId();
        return TenantContext.callPlatform(() -> tx.execute(st -> {
            long current = jdbc.sql("SELECT version FROM platform.message_template WHERE code = :c FOR UPDATE").param("c", template.name())
                    .query(Long.class).optional().orElseThrow(() -> YuzplusException.notFound("error.notFound"));
            if (current != version) {
                throw YuzplusException.conflict("msgTemplate.stale");
            }
            jdbc.sql("""
                            UPDATE platform.message_template_text
                            SET subject_latn = NULL, subject_cyrl = NULL, subject_ru = NULL, body_latn = NULL, body_cyrl = NULL, body_ru = NULL,
                                button_text_latn = NULL, button_text_cyrl = NULL, button_text_ru = NULL, button_url = NULL
                            WHERE template_code = :c""")
                    .param("c", template.name()).update();
            jdbc.sql("UPDATE platform.message_template SET version = version + 1, updated_at = now(), updated_by = :a WHERE code = :c")
                    .param("a", me).param("c", template.name()).update();
            admins.audit(me, "platform.templateReset", null, Map.of("template", template.name()), request.getRemoteAddr());
            return detail(template);
        }));
    }

    // ===== SA4-2: sinov xabari va yuborishlar jurnali =====

    /** Sinov xabaridan bir daqiqada koʻpi bilan (bitta xodim). */
    static final int TEST_PER_MINUTE = 5;

    record MessageTestRequest(@NotBlank @Schema(allowableValues = {"EMAIL", "SMS", "TELEGRAM"}) String channel,
            @Schema(nullable = true, allowableValues = {"uz-Latn", "uz-Cyrl", "ru"}, description = "Matn tili; boʻsh — uz-Latn") String locale) {}

    record MessageSendResult(@Schema(allowableValues = {"SENT", "FAILED", "SKIPPED"}) String status,
            @Schema(nullable = true, allowableValues = {"NOT_CONNECTED", "NOT_CONFIGURED", "NOT_LINKED", "NO_RECIPIENT", "SEND_ERROR"}) String reason) {}

    @PostMapping("/{code}/test")
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA4: sinov xabarini yuborish", description = "Saqlangan matn namuna qiymatlari bilan joriy platforma xodimiga: Telegram — bot orqali "
            + "(xodim Telegram’ni bogʻlagan boʻlishi kerak); SMS — provayder ulanmagan, Email — pochta xizmati sozlanmagan (SKIPPED). "
            + "Natija yuborishlar jurnaliga yoziladi. Bir daqiqada koʻpi bilan " + TEST_PER_MINUTE + " ta — aks holda 429.")
    MessageSendResult testMessageTemplate(@PathVariable String code, @Valid @RequestBody MessageTestRequest body) {
        MessageTemplate template = template(code);
        Channel ch = channel(body.channel());
        if (ch == null || !template.channels.contains(ch)) {
            throw YuzplusException.badRequest("msgTemplate.channelUnknown", body.channel());
        }
        String locale = body.locale() == null || body.locale().isBlank() ? "uz-Latn" : body.locale();
        if (!List.of(PlatformMessages.LOCALES).contains(locale)) {
            throw YuzplusException.badRequest("error.request");
        }
        long me = admins.currentAccountId();
        if (!limits.tryAcquire("platform.messageTest", String.valueOf(me), TEST_PER_MINUTE)) {
            throw new YuzplusException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "error.tooManyRequests");
        }
        PlatformMessages.Result r = messages.sendTest(template, ch, locale, me);
        return new MessageSendResult(r.status().name(), r.reason() == null ? null : r.reason().name());
    }

    @GetMapping("/{code}/log")
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA4: shablon yuborishlari", description = "Yuborish jurnali (yangisi birinchi): avtomatik xabarlar va sinovlar. "
            + "Qabul qiluvchi — faqat turi (telefon, chat, manzil koʻrsatilmaydi). Filtr: holat, kanal; koʻpi bilan 200 ta.")
    List<PlatformMessages.MessageLogRow> messageTemplateLog(@PathVariable String code,
            @Parameter(description = "SENT, FAILED yoki SKIPPED") @RequestParam(required = false) String status,
            @Parameter(description = "EMAIL, SMS yoki TELEGRAM") @RequestParam(required = false) String channel,
            @RequestParam(defaultValue = "50") int limit) {
        MessageTemplate template = template(code);
        PlatformMessages.Status st = null;
        if (status != null && !status.isBlank()) {
            st = java.util.Arrays.stream(PlatformMessages.Status.values()).filter(v -> v.name().equals(status)).findFirst()
                    .orElseThrow(() -> YuzplusException.badRequest("error.request"));
        }
        Channel ch = null;
        if (channel != null && !channel.isBlank()) {
            ch = channel(channel);
            if (ch == null) {
                throw YuzplusException.badRequest("error.request");
            }
        }
        return messages.log(template, st, ch, Math.clamp(limit, 1, 200));
    }

    private static MessageTemplate template(String code) {
        return MessageTemplate.of(code).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    private static Channel channel(String name) {
        for (Channel c : Channel.values()) {
            if (c.name().equals(name)) {
                return c;
            }
        }
        return null;
    }

    private static List<String> missing(Set<Channel> all, Set<Channel> given) {
        Set<Channel> left = new HashSet<>(all);
        left.removeAll(given);
        return left.stream().map(Enum::name).sorted().toList();
    }

    /** Oʻzgaruvchilar, Email mavzusi, SMS uzunligi. */
    static void validate(MessageTemplate template, Channel ch, MessageTextUpdate t, PlatformMessages.Links links) {
        List<String> fields = new ArrayList<>(List.of(t.bodyLatn(), t.bodyRu()));
        if (t.bodyCyrl() != null) {
            fields.add(t.bodyCyrl());
        }
        if (ch == Channel.EMAIL) {
            if (t.subjectLatn() == null || t.subjectLatn().isBlank() || t.subjectRu() == null || t.subjectRu().isBlank()) {
                throw YuzplusException.badRequest("msgTemplate.subjectRequired");
            }
            fields.add(t.subjectLatn());
            fields.add(t.subjectRu());
            if (t.subjectCyrl() != null) {
                fields.add(t.subjectCyrl());
            }
        }
        for (String f : fields) {
            List<String> bad = MessageTexts.unknownVariables(f, template.variables);
            if (!bad.isEmpty()) {
                throw YuzplusException.badRequest("msgTemplate.unknownVariable", "{" + bad.getFirst() + "}");
            }
        }
        if (ch == Channel.TELEGRAM) {
            Button b = button(t.button(), links);
            if (b != null) {
                for (String f : java.util.Arrays.asList(b.latn(), b.cyrl(), b.ru(), b.url())) {
                    List<String> bad = f == null ? List.of() : MessageTexts.unknownVariables(f, template.variables);
                    if (!bad.isEmpty()) {
                        throw YuzplusException.badRequest("msgTemplate.unknownVariable", "{" + bad.getFirst() + "}");
                    }
                }
            }
        }
        if (ch == Channel.SMS) {
            String cyrl = t.bodyCyrl() == null || t.bodyCyrl().isBlank() ? MessageTexts.toCyrl(t.bodyLatn().strip()) : t.bodyCyrl();
            for (String f : List.of(t.bodyLatn(), t.bodyRu(), cyrl)) {
                if (MessageTexts.smsParts(MessageTexts.render(f.strip(), MessageTemplate.SAMPLE)) > SMS_MAX_PARTS) {
                    throw YuzplusException.badRequest("msgTemplate.smsTooLong", SMS_MAX_PARTS);
                }
            }
        }
    }

    /**
     * Audit uchun: kanalda nima oʻzgargani — «enabled», «latn», «cyrl», «ru» (vergul bilan; mavzu va matn birga). Solishtirish
     * koʻrinadigan (samarali) matn boʻyicha: avtomatik kirill lotincha oʻzgarsa — «cyrl» ham oʻzgargan.
     */
    static String changes(Row r, MessageTextUpdate t, String latn, String sLatn) {
        MessageTemplateText before = r.view();
        boolean email = r.channel() == Channel.EMAIL;
        String cyrl = Objects.requireNonNullElse(blankToNull(t.bodyCyrl()), MessageTexts.toCyrl(latn));
        String ru = t.bodyRu().strip();
        List<String> out = new ArrayList<>();
        if (before.enabled() != t.enabled()) {
            out.add("enabled");
        }
        if (!latn.equals(before.bodyLatn()) || email && !sLatn.equals(before.subjectLatn())) {
            out.add("latn");
        }
        if (!cyrl.equals(before.bodyCyrl())
                || email && !Objects.requireNonNullElse(blankToNull(t.subjectCyrl()), MessageTexts.toCyrl(sLatn)).equals(before.subjectCyrl())) {
            out.add("cyrl");
        }
        if (!ru.equals(before.bodyRu()) || email && !t.subjectRu().strip().equals(before.subjectRu())) {
            out.add("ru");
        }
        return String.join(",", out);
    }

    /** Saqlanadigan tugma (uz-Cyrl — kiritilgan yoki null); hammasi boʻsh — {@code null}. */
    record Button(String latn, String cyrl, String ru, String url) {

        static Button of(Row r) {
            return r.buttonUrl() == null ? null : new Button(r.buttonLatn(), r.buttonCyrl(), r.buttonRu(), r.buttonUrl());
        }
    }

    /**
     * Tugma: toʻliq (havola + oʻzbekcha va ruscha matn) yoki umuman yoʻq; havola — {@link PlatformMessages.Links#storable}: haqiqiy toʻlov
     * havolasi bilan yakuniy havola yaroqli va ruxsat etilgan xostga boʻlishi kerak.
     */
    static Button button(MessageButtonUpdate b, PlatformMessages.Links links) {
        if (b == null) {
            return null;
        }
        String latn = blankToNull(b.textLatn());
        String cyrl = blankToNull(b.textCyrl());
        String ru = blankToNull(b.textRu());
        String url = blankToNull(b.url());
        if (latn == null && cyrl == null && ru == null && url == null) {
            return null;
        }
        if (latn == null || ru == null || url == null) {
            throw YuzplusException.badRequest("msgTemplate.buttonIncomplete");
        }
        if (!links.storable(url)) {
            throw YuzplusException.badRequest("msgTemplate.buttonUrl");
        }
        return new Button(latn, cyrl == null || cyrl.equals(MessageTexts.toCyrl(latn)) ? null : cyrl, ru, url);
    }

    /** Shablonning tugma havolasida ishlatish mumkin boʻlgan oʻzgaruvchilari (avtomatik yuborishda qiymati beriladiganlari). */
    static List<String> buttonVariables(MessageTemplate template) {
        return template.variables.stream().filter(PlatformMessages.LINK_VARIABLES::contains).toList();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    /** Standart (yoki avtomatik) bilan bir xil — {@code null} (standart sifatida saqlanadi). */
    private static String ownOrNull(String value, String standard) {
        return value == null || value.equals(standard) ? null : value;
    }
}
