package uz.yuzplus.shared.settings;

import java.math.BigDecimal;

/**
 * Tizim sozlamalari (prototip Settings). {@code section} — sahifadagi bo'lim, {@code scope} — kim o'zgartiradi:
 * {@code DIRECTOR} (settings.edit) yoki {@code SECURITY} (settings.security — Direktor va Bosh administrator).
 */
public enum SettingKey {
    expiryWarnDays(Section.WH, Kind.DAY, Scope.DIRECTOR),
    invRemindDays(Section.WH, Kind.DAY, Scope.DIRECTOR),
    /** Q12-1 (egasi 12.12.2026): markirovkachida qatʼiy navbat — 1 yoqilgan (standart), 0 — avvalgi roʻyxat koʻrinishi. */
    markerStrictQueue(Section.WH, Kind.BOOL, Scope.DIRECTOR),
    /** MK2 (egasi 23.12.2026): «Kirimda yoʻq kod markirovkadan oʻtmaydi» — 1 yoqilgan, 0 oʻchiq (standart; MK1 ogohlantirish rejimi). */
    markingStrictCodes(Section.WH, Kind.BOOL, Scope.DIRECTOR),
    /** Kirimda yaroqlilik muddati shuncha kundan kam qolsa — ogohlantirish (HQ3, egasi 01.12.2026; standart 90). */
    receiptMinShelfDays(Section.WH, Kind.DAY, Scope.DIRECTOR),
    /** KR1.2 (egasi 01.12.2026): shu taʼminotchidan shu mahsulot+partiya shuncha kun ichida kiritilgan boʻlsa — ogohlantirish (standart 30). */
    receiptDupDays(Section.WH, Kind.DAY, Scope.DIRECTOR),
    /** Q12-5: Oʻrtacha sotuv — standart davr, oy (1 — 4 hafta, 3, 6; standart 3). */
    avgSalesPeriod(Section.WH, Kind.AVGP, Scope.DIRECTOR),
    /** Q12-5: Oʻrtacha sotuv — zaxira kunlari (standart 30). */
    avgSalesReserveDays(Section.WH, Kind.DAY, Scope.DIRECTOR),
    /** Q12-5: Oʻrtacha sotuv — taʼminotchi muddati boʻlmasa standart yetkazish muddati, kun (standart 5). */
    avgSalesLeadDays(Section.WH, Kind.DAY, Scope.DIRECTOR),
    orderLateDays(Section.SALES, Kind.DAY, Scope.DIRECTOR),
    /** OK3 (egasi 01.12.2026): savdo rejasida KPI foizining standarti, % (7,5) — Direktor har reja uchun oʻzgartiradi. */
    kpiDefaultPct(Section.SALES, Kind.DPCT, Scope.DIRECTOR),
    limitBranchPct(Section.SALES, Kind.PCT, Scope.DIRECTOR),
    overdueDirDays(Section.SALES, Kind.DAY, Scope.DIRECTOR),
    priceWarnPct(Section.SALES, Kind.PCT, Scope.DIRECTOR),
    /** Mijozdan qaytarish muddati, kun (O8, egasi 13.11.2026): yetkazilgandan keyin; 0 — cheksiz. */
    returnDays(Section.SALES, Kind.RDAY, Scope.DIRECTOR),
    /** Referent narx bilan solishtirishda ruxsat etilgan farq, % (O14, egasi 17.11.2026): shu oraliqda — «Mos». */
    refPriceTolPct(Section.SALES, Kind.PCT, Scope.DIRECTOR),
    /** CHT-5 (egasi 11.12.2026): oʻqilmagan chat xabari shuncha daqiqadan keyin Telegramga eslatiladi (standart 30). */
    chatRemindMin(Section.SALES, Kind.MIN, Scope.DIRECTOR),
    cashBranchApprove(Section.MONEY, Kind.SUM, Scope.DIRECTOR),
    hcDirApprove(Section.MONEY, Kind.SUM, Scope.DIRECTOR),
    ivDirApprove(Section.MONEY, Kind.SUM, Scope.DIRECTOR),
    /** Bitta yoʻl xarajati limiti, soʻm (HD2, egasi 23.11.2026): oshsa kassirga «Limitdan oshgan» belgisi; 0 — oʻchiq (standart). */
    tripExpenseLimit(Section.MONEY, Kind.RSUM, Scope.DIRECTOR),
    /** Q12-3/Q12-5 (egasi 12.12.2026): kunni yopishda izohsiz ruxsat etilgan kassa farqi, soʻm (0 — har qanday farqqa izoh; standart 0). */
    cashCloseTolerance(Section.MONEY, Kind.RSUM, Scope.DIRECTOR),
    /** V2-M4-7: haydovchi javobgarligidagi pul + tasdiqlanmagan qarzlar shu summadan oshsa — yangi reys berilmaydi; 0 — oʻchiq (standart). */
    driverLimit(Section.MONEY, Kind.RSUM, Scope.DIRECTOR),
    /** AI2-1 (egasi 23.12.2026): mijoz qarzining muddati shuncha kundan oshsa — «Toʻlamaslik xavfi» ogohlantirishi (standart 30). */
    aiDebtOverdueDays(Section.MONEY, Kind.DAY, Scope.DIRECTOR),
    /** AI2-1: haydovchi qoʻlidagi naqd shuncha kundan beri kassaga topshirilmagan boʻlsa — ogohlantirish (standart 1). */
    aiCashHoldDays(Section.MONEY, Kind.DAY, Scope.DIRECTOR),
    /** AI2-1: buyurtma qatorida chegirma shu foizdan kam boʻlmasa — «Katta chegirma» ogohlantirishi (standart 10). */
    aiDiscountPct(Section.MONEY, Kind.NPCT, Scope.DIRECTOR),
    /** AI2-2: buyurtma qatori narxi amaldagi narxdan shu foizdan koʻp farq qilsa — «Notoʻgʻri narx» ogohlantirishi (standart 5). */
    aiPriceOffPct(Section.MONEY, Kind.NPCT, Scope.DIRECTOR),
    /** Q12-5: ishga kelish vaqti, kun boshidan daqiqa (08:00 = 480) — xodimlar hisoboti uchun. */
    workStart(Section.STAFF, Kind.TIME, Scope.DIRECTOR),
    /** Q12-5: kechikish ruxsati, daqiqa (standart 10). */
    lateGraceMin(Section.STAFF, Kind.GRACE, Scope.DIRECTOR),
    /** Q12-5: xato uchun jarima summasi, soʻm (0 — oʻchiq). */
    errorFine(Section.STAFF, Kind.RSUM, Scope.DIRECTOR),
    /** Q12-5: Telegram kunlik hisobot vaqti, kun boshidan daqiqa (18:30 = 1110). */
    telegramReportTime(Section.TG, Kind.TIME, Scope.DIRECTOR),
    /** TK-10 (egasi 23.12.2026): ertalabki Telegram xulosa — 1 yoqilgan, 0 oʻchiq (standart). Qabul qiluvchilar — kunlik hisobotniki. */
    telegramMorningOn(Section.TG, Kind.BOOL, Scope.DIRECTOR),
    /** TK-10: ertalabki xulosa vaqti, kun boshidan daqiqa (08:00 = 480, Toshkent). */
    telegramMorningTime(Section.TG, Kind.TIME, Scope.DIRECTOR),
    pwMin(Section.SEC, Kind.LEN, Scope.SECURITY),
    sessionMin(Section.SEC, Kind.MIN, Scope.SECURITY),
    /** XV-4 (egasi 08.12.2026): sessiyaning mutlaq muddati, soat (faollikdan qatʼi nazar; standart 12). */
    sessionMaxHours(Section.SEC, Kind.HOUR, Scope.SECURITY),
    pinTries(Section.SEC, Kind.TRIES, Scope.SECURITY),
    pinLockMin(Section.SEC, Kind.LOCK, Scope.SECURITY);

    public enum Section { WH, SALES, MONEY, STAFF, TG, SEC }

    public enum Scope { DIRECTOR, SECURITY }

    /** Qiymat turi va ruxsat etilgan oraliq (prototip KIND). SUM — so'm (2 xona), qolganlari butun son. */
    public enum Kind {
        DAY(1, 365), PCT(0, 100), SUM(0, 0), LEN(6, 64), MIN(5, 480), TRIES(1, 10), LOCK(1, 120),
        /** Soat (sessiyaning mutlaq muddati). */
        HOUR(1, 24),
        /** Kun, 0 — cheksiz (qaytarish muddati). */
        RDAY(0, 365),
        /** So'm, 0 — o'chiq (limit). */
        RSUM(0, 0),
        /** Foiz, ikki xonagacha kasr (masalan 7,5). */
        DPCT(0, 100),
        /** Yoqilgan / oʻchirilgan: 1 yoki 0 (Q12-1). */
        BOOL(0, 1),
        /** Kun vaqti — kun boshidan daqiqa (00:00–23:59). */
        TIME(0, 1439),
        /** Daqiqa, 0 ruxsat (kechikish ruxsati). */
        GRACE(0, 120),
        /** Oʻrtacha sotuv davri, oy: faqat 1 (4 hafta), 3 yoki 6. */
        AVGP(1, 6),
        /** Foiz, butun son, 1–100: 0 qoidani jim oʻchirib qoʻymasin (AI2-1 katta chegirma chegarasi). */
        NPCT(1, 100);

        private final long min;
        private final long max;

        Kind(long min, long max) {
            this.min = min;
            this.max = max;
        }

        public long min() {
            return min;
        }

        public long max() {
            return max;
        }

        /** Qiymat to'g'rimi: SUM — 0 dan katta, 2 xonagacha; boshqalari — butun son va oraliqda. */
        public boolean valid(BigDecimal v) {
            if (v == null) {
                return false;
            }
            if (this == SUM || this == RSUM) {
                return (this == RSUM ? v.signum() >= 0 : v.signum() > 0) && v.stripTrailingZeros().scale() <= 2
                        && v.compareTo(new BigDecimal("1000000000000")) <= 0;
            }
            if (this == AVGP) {
                return v.stripTrailingZeros().scale() <= 0 && (v.intValue() == 1 || v.intValue() == 3 || v.intValue() == 6);
            }
            if (this == DPCT) {
                return v.stripTrailingZeros().scale() <= 2 && v.compareTo(BigDecimal.ZERO) >= 0 && v.compareTo(BigDecimal.valueOf(max)) <= 0;
            }
            return v.stripTrailingZeros().scale() <= 0 && v.compareTo(BigDecimal.valueOf(min)) >= 0 && v.compareTo(BigDecimal.valueOf(max)) <= 0;
        }
    }

    private final Section section;
    private final Kind kind;
    private final Scope scope;

    SettingKey(Section section, Kind kind, Scope scope) {
        this.section = section;
        this.kind = kind;
        this.scope = scope;
    }

    public Section section() {
        return section;
    }

    public Kind kind() {
        return kind;
    }

    public Scope scope() {
        return scope;
    }
}
