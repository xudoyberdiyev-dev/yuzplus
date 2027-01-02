package uz.yuzplus.finance;

import uz.yuzplus.finance.PartyLedger.DocRef;
import uz.yuzplus.shared.security.Actor;

/**
 * 100% oldindan toʻlangan kirim (SPEC 5.1): summa taʼminotchining mavjud avansidan yopiladi, yetmagan qismi qarz boʻlib qoladi. Oddiy avans
 * hisobi (AH) yoziladi — faqat shu kirimga. Ikkala metod kirim tranzaksiyasi ichida chaqiriladi.
 */
public interface ReceiptAdvances {

    /** Kirim qarzi jurnalga yozilgach: taʼminotchi qulfi ostida eng eski avansdan boshlab yopadi; avans yoʻq — hech narsa yozilmaydi. */
    void settle(Actor actor, DocRef receipt, long branchId, long supplierId);

    /** Kirim bekor qilinganda (qarz teskari yozilishidan OLDIN): {@link #settle} yozgan AH bekor boʻladi — avans oʻz toʻloviga qaytadi. */
    void release(Actor actor, DocRef receipt, long branchId, long supplierId);
}
