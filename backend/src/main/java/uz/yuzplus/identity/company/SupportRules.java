package uz.yuzplus.identity.company;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * SA5-1: murojaat qoidalari (dizayn «Qoidalar» → «Murojaatlar va SLA») — sof hisob, Spring’siz.
 *
 * <ul>
 *   <li>Birinchi javob muddati: Yuqori — 1 soat, Oʻrta — 4 soat (kalendar vaqti), Past — 1 ish kuni = 9 ish soati
 *       (09:00–18:00, dushanba–juma, Toshkent).
 *   <li>SLA holati: javob berilgan — MET (muddatida) yoki LATE; berilmagan — 30 daqiqadan kam qolsa SOON, oʻtgan boʻlsa OVERDUE, aks holda OK;
 *       javobsiz hal qilingan/yopilgan — NONE.
 *   <li>Holat oʻtishlari — {@link #allowed}; hal qilish va yopish — {@code support.assign} (Egasi, Qoʻllab-quvvatlash).
 * </ul>
 */
final class SupportRules {

    static final ZoneId ZONE = ZoneId.of("Asia/Tashkent");
    static final LocalTime DAY_START = LocalTime.of(9, 0);
    static final LocalTime DAY_END = LocalTime.of(18, 0);
    static final Duration SOON = Duration.ofMinutes(30);
    /** «Mijoz javobi kutilmoqda»: shuncha kundan keyin eslatma … */
    static final int WAITING_REMIND_DAYS = 3;
    /** … va shuncha kundan keyin avtomatik «Hal qilindi». */
    static final int WAITING_RESOLVE_DAYS = 7;

    enum Priority {
        HIGH,
        MEDIUM,
        LOW
    }

    enum Status {
        NEW,
        IN_PROGRESS,
        WAITING,
        RESOLVED,
        CLOSED;

        boolean open() {
            return this == NEW || this == IN_PROGRESS || this == WAITING;
        }
    }

    enum Sla {
        OK,
        SOON,
        OVERDUE,
        MET,
        LATE,
        NONE
    }

    private SupportRules() {}

    /** Birinchi javob muddati — yaratilgan vaqt va ustuvorlikdan. */
    static Instant firstResponseDue(Instant created, Priority priority) {
        return switch (priority) {
            case HIGH -> created.plus(Duration.ofHours(1));
            case MEDIUM -> created.plus(Duration.ofHours(4));
            case LOW -> addBusiness(created, Duration.ofHours(9));
        };
    }

    /** Ish vaqtini qoʻshish: ish vaqtidan tashqaridagi boshlanish — keyingi ish kunining 09:00 idan. */
    static Instant addBusiness(Instant from, Duration amount) {
        ZonedDateTime t = from.atZone(ZONE);
        Duration left = amount;
        while (true) {
            t = alignToBusiness(t);
            ZonedDateTime end = t.toLocalDate().atTime(DAY_END).atZone(ZONE);
            Duration today = Duration.between(t, end);
            if (left.compareTo(today) <= 0) {
                return t.plus(left).toInstant();
            }
            left = left.minus(today);
            t = end; // keyingi aylanishda ertangi ish kuniga
        }
    }

    private static ZonedDateTime alignToBusiness(ZonedDateTime t) {
        ZonedDateTime x = t;
        while (true) {
            boolean weekend = x.getDayOfWeek() == DayOfWeek.SATURDAY || x.getDayOfWeek() == DayOfWeek.SUNDAY;
            LocalTime time = x.toLocalTime();
            if (weekend || !time.isBefore(DAY_END)) {
                x = x.toLocalDate().plusDays(1).atTime(DAY_START).atZone(ZONE);
            } else if (time.isBefore(DAY_START)) {
                x = x.toLocalDate().atTime(DAY_START).atZone(ZONE);
            } else {
                return x;
            }
        }
    }

    /** SLA holati {@code now} paytida. */
    static Sla sla(Status status, Instant due, Instant firstResponse, Instant now) {
        if (firstResponse != null) {
            return firstResponse.isAfter(due) ? Sla.LATE : Sla.MET;
        }
        if (!status.open()) {
            return Sla.NONE;
        }
        if (!now.isBefore(due)) {
            return Sla.OVERDUE;
        }
        return Duration.between(now, due).compareTo(SOON) < 0 ? Sla.SOON : Sla.OK;
    }

    /**
     * Qoʻlda holat oʻzgartirish: yopilgan — oxirgi; NEW ga qaytib boʻlmaydi; hal qilingan → yopilgan yoki qayta ochish (Jarayonda);
     * ochiq holatlar orasida — erkin; ochiqdan → hal qilindi. Ochiqdan toʻgʻridan-toʻgʻri yopib boʻlmaydi (avval «Hal qilindi»).
     */
    static boolean allowed(Status from, Status to) {
        if (from == to || from == Status.CLOSED || to == Status.NEW) {
            return false;
        }
        if (from == Status.RESOLVED) {
            return to == Status.CLOSED || to == Status.IN_PROGRESS;
        }
        return to != Status.CLOSED;
    }

    /** Shu holatga oʻtkazish uchun {@code support.assign} kerakmi (hal qilish va yopish). */
    static boolean needsAssign(Status to) {
        return to == Status.RESOLVED || to == Status.CLOSED;
    }

    /** Mijoz yozganda yangi holat: kutish va hal qilingan — Jarayonda; yangi — yangi qoladi; yopilgan — yozib boʻlmaydi (null). */
    static Status afterCustomerMessage(Status s) {
        return switch (s) {
            case NEW -> Status.NEW;
            case IN_PROGRESS, WAITING, RESOLVED -> Status.IN_PROGRESS;
            case CLOSED -> null;
        };
    }
}
