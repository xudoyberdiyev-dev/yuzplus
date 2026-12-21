package uz.yuzplus.finance;

import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;

/**
 * V2-M4-2: javobgarlik jurnali — finance modulining ochiq API'si. Har pul harakati «kimdan» → «kimga» musbat summa bilan qoʻshiladi
 * ({@code custody_entry}, faqat qoʻshiladi); kim qoʻlida qancha — faqat jurnaldan. Buxgalteriya qarzi (PartyLedger) bu yerda oʻzgarmaydi.
 * Chaqiruvchi tranzaksiyasida (hujjat o'tkazish bilan bitta tranzaksiya).
 */
public interface CustodyJournal {

    /** Pul egasi turi. CUSTOMER — counterparty, DRIVER — employee, CASHBOX — money_account, ONLINE — trip_online_payment, LOSS — filial. */
    enum Holder { CUSTOMER, DRIVER, CASHBOX, ONLINE, LOSS, OPENING }

    enum Event {
        /** Bekatda haydovchi mijozdan naqd oldi. */
        CASH_COLLECTED,
        /** Bekatda online toʻlov — kassir tasdigʻini kutadi. */
        ONLINE_PENDING,
        ONLINE_CONFIRMED,
        ONLINE_REJECTED,
        /** Haydovchi naqdni kassaga topshirdi. */
        CASH_HANDOVER,
        /** Kassir: «mijoz toʻlamagan» — summa mijoz qarziga qaytdi. */
        CASH_UNPAID,
        /** Kassir: ortiqcha qabul — haydovchidan kassaga (mijozga toʻlov boʻlib yoziladi). */
        CASH_OVERAGE,
        /** Kassaga tushmagan farq — haydovchi kamomadi. */
        DRIVER_SHORTAGE,
        SHORTAGE_REPAID,
        SHORTAGE_WRITTEN_OFF,
        /** Mijoz «haydovchiga toʻladim» dedi (V2-M4-1). */
        DEBT_CLAIMED_PAID,
        OPENING
    }

    record Party(Holder type, long id) {

        public static Party customer(long counterpartyId) {
            return new Party(Holder.CUSTOMER, counterpartyId);
        }

        public static Party driver(long employeeId) {
            return new Party(Holder.DRIVER, employeeId);
        }

        public static Party cashbox(long accountId) {
            return new Party(Holder.CASHBOX, accountId);
        }

        public static Party online(long onlinePaymentId) {
            return new Party(Holder.ONLINE, onlinePaymentId);
        }

        public static Party loss(long branchId) {
            return new Party(Holder.LOSS, branchId);
        }
    }

    /** Hujjat bogʻlanishi (ixtiyoriy). */
    record Ref(Long tripId, Long stopId, Long orderId) {

        public static final Ref NONE = new Ref(null, null, null);

        public static Ref stop(long tripId, long stopId, Long orderId) {
            return new Ref(tripId, stopId, orderId);
        }
    }

    /** Harakatni yozadi. Summa 0 boʻlsa — hech narsa; manfiy — xato. */
    void move(Actor actor, long branchId, Event event, Party from, Party to, Money amount, Ref ref, String note);
}
