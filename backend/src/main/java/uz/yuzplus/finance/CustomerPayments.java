package uz.yuzplus.finance;

import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;

/**
 * Mijozdan to'lov (MT) — finance modulining ochiq API'si. Haydovchidagi pul (SPEC 5.4): Kassir qabul qiladi → MT darhol
 * o'tkaziladi (eng eski qarzdan taqsimlanadi, ortig'i avans), mijoz qarzi kamayadi, pul kassaga tushadi. Chaqiruvchi tranzaksiyasida.
 */
public interface CustomerPayments {

    record Posted(long id, String number) {}

    Posted acceptDriverCash(Actor actor, long branchId, long customerId, long accountId, Money amount, String sourceRef, String note);

    /**
     * HD5: haydovchi bekatda olgan online to'lov (karta, Click, Payme, bank) — Kassir/Hisobchi pul tushganini tasdiqlagach MT darhol
     * o'tkaziladi (eng eski qarzdan), hisob — terminal yoki bank (filialniki, faol). Chaqiruvchi tranzaksiyasida.
     */
    Posted acceptOnline(Actor actor, long branchId, long customerId, long accountId, Money amount, String sourceRef, String note);
}
