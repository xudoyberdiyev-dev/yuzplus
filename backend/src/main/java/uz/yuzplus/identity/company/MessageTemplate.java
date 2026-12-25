package uz.yuzplus.identity.company;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * SA4-1: platforma xabar shablonlari — hodisa, vaqt, kanallar va ruxsat etilgan oʻzgaruvchilar kodda qatʼiy (dizayn «Sozlamalar 12b»:
 * «Hodisa va vaqt tizimda belgilangan, matn va kanallarni oʻzgartirish mumkin»). Matnlar va kanal yoqilgani — {@code platform.message_template_text} (P13).
 */
enum MessageTemplate {
    INVOICE_ISSUED(Set.of(Channel.EMAIL, Channel.SMS, Channel.TELEGRAM), true,
            List.of("kompaniya_nomi", "hisob_faktura_raqami", "summa", "tolov_muddati", "tolov_havolasi")),
    PAYMENT_REMINDER(Set.of(Channel.SMS, Channel.TELEGRAM), true,
            List.of("kompaniya_nomi", "hisob_faktura_raqami", "summa", "tolov_muddati", "tolov_havolasi")),
    PAYMENT_OVERDUE(Set.of(Channel.EMAIL, Channel.SMS, Channel.TELEGRAM), true,
            List.of("kompaniya_nomi", "hisob_faktura_raqami", "summa", "tolov_muddati", "toxtatish_sanasi", "tolov_havolasi")),
    SUSPEND_WARNING(Set.of(Channel.SMS, Channel.TELEGRAM), true,
            List.of("kompaniya_nomi", "hisob_faktura_raqami", "summa", "toxtatish_sanasi", "qolgan_kun", "tolov_havolasi")),
    COMPANY_SUSPENDED(Set.of(Channel.EMAIL, Channel.SMS, Channel.TELEGRAM), true,
            List.of("kompaniya_nomi", "summa", "tolov_havolasi")),
    TRIAL_ENDING(Set.of(Channel.EMAIL, Channel.TELEGRAM), false,
            List.of("kompaniya_nomi", "qolgan_kun", "sinov_tugash_sanasi", "tarif_havolasi")),
    TARIFF_CHANGE(Set.of(Channel.EMAIL, Channel.SMS, Channel.TELEGRAM), false,
            List.of("kompaniya_nomi", "tarif_nomi", "kuchga_kirish_sanasi", "ozgarish")),
    COMPANY_ADMIN_INVITE(Set.of(Channel.SMS, Channel.TELEGRAM), false,
            List.of("kompaniya_nomi", "kirish_havolasi", "amal_muddati")),
    STAFF_INVITE(Set.of(Channel.EMAIL), false, List.of("xodim_ismi", "kirish_havolasi", "amal_muddati")),
    /** SA5-1: murojaatga javob — murojaatchiga (Telegram; SMS — provayder ulanmagan). */
    SUPPORT_REPLY(Set.of(Channel.SMS, Channel.TELEGRAM), false, List.of("kompaniya_nomi", "murojaat_raqami", "mavzu", "javob")),
    /** SA5-1: «Mijoz javobi kutilmoqda» — 3 kundan keyin eslatma. */
    SUPPORT_WAITING(Set.of(Channel.SMS, Channel.TELEGRAM), false, List.of("kompaniya_nomi", "murojaat_raqami", "mavzu")),
    /** SA5-1: 7 kun javob boʻlmasa — avtomatik «Hal qilindi». */
    SUPPORT_AUTO_RESOLVED(Set.of(Channel.SMS, Channel.TELEGRAM), false, List.of("kompaniya_nomi", "murojaat_raqami", "mavzu")),
    /** SA5-1: birinchi javob muddati oʻtdi — masʼul xodimga (masʼulsiz — Egasi va Qoʻllab-quvvatlash xodimlariga). */
    SUPPORT_SLA_BREACH(Set.of(Channel.TELEGRAM), false, List.of("kompaniya_nomi", "murojaat_raqami", "mavzu", "ustuvorlik", "muddat")),
    MAINTENANCE(Set.of(Channel.TELEGRAM), false, List.of("sana", "boshlanish", "tugash")),
    DOC_VERSION(Set.of(Channel.EMAIL, Channel.TELEGRAM), false,
            List.of("kompaniya_nomi", "hujjat_nomi", "versiya", "kuchga_kirish_sanasi"));

    /** Yuborish kanali. SMS — provayder ulanmagan (egasi qarori), Email — pochta xizmati tanlanmagan; Telegram — mavjud bot. */
    enum Channel {
        EMAIL,
        SMS,
        TELEGRAM
    }

    /** «Koʻrinish namunasi» qiymatlari (dizayn «Namuna maʼlumotlar» — Shifo-Nur Farm Distribyutsiya). */
    static final Map<String, String> SAMPLE = Map.ofEntries(
            Map.entry("kompaniya_nomi", "Shifo-Nur Farm Distribyutsiya"),
            Map.entry("summa", "1\u00a0200\u00a0000,00"),
            Map.entry("tolov_muddati", "13.11.2026"),
            Map.entry("hisob_faktura_raqami", "HF-2026-0412"),
            Map.entry("tolov_havolasi", "100plus.uz/pay/0412"),
            Map.entry("qolgan_kun", "2"),
            Map.entry("toxtatish_sanasi", "27.11.2026"),
            Map.entry("sinov_tugash_sanasi", "27.11.2026"),
            Map.entry("tarif_havolasi", "100plus.uz/tarif"),
            Map.entry("tarif_nomi", "Biznes"),
            Map.entry("kuchga_kirish_sanasi", "01.01.2027"),
            Map.entry("ozgarish", "oylik narx 1\u00a0350\u00a0000,00 soʻm"),
            Map.entry("kirish_havolasi", "100plus.uz/i/7Kq2"),
            Map.entry("amal_muddati", "72"),
            Map.entry("xodim_ismi", "Madina Rasulova"),
            Map.entry("sana", "13.12.2026"),
            Map.entry("boshlanish", "01:00"),
            Map.entry("tugash", "03:00"),
            Map.entry("hujjat_nomi", "Ommaviy oferta"),
            Map.entry("versiya", "2.2"),
            Map.entry("murojaat_raqami", "1051"),
            Map.entry("mavzu", "Ombordagi qoldiq notoʻgʻri koʻrinmoqda"),
            Map.entry("javob", "Qoldiq tuzatildi: endi 96 quti koʻrinadi."),
            Map.entry("ustuvorlik", "Yuqori"),
            Map.entry("muddat", "25.11.2026 16:15"));

    final Set<Channel> channels;
    /** Toʻlov shabloni — matnda {@code {tolov_havolasi}} boʻlmasa ogohlantirish (Qoidalar «Shablonlar»). */
    final boolean payment;
    final List<String> variables;

    MessageTemplate(Set<Channel> channels, boolean payment, List<String> variables) {
        this.channels = channels;
        this.payment = payment;
        this.variables = variables;
    }

    static Optional<MessageTemplate> of(String code) {
        for (MessageTemplate t : values()) {
            if (t.name().equals(code)) {
                return Optional.of(t);
            }
        }
        return Optional.empty();
    }
}
