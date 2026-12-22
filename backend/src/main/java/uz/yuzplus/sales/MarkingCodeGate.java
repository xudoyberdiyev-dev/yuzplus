package uz.yuzplus.sales;

import java.util.Optional;
import uz.yuzplus.shared.error.YuzplusException;

/**
 * INT-1: markirovkani yakunlashdan oldingi tashqi tekshiruv darvozasi (Asl Belgisi «qatʼiy rejimi»). sales moduli faqat shu
 * interfeysni biladi; amalga oshirishni integration moduli beradi (boʻlmasa — tekshiruv yoʻq). Standart (ogohlantirish rejimi)
 * hech narsani toʻxtatmaydi; xizmat ishlamasa ham buyurtma toʻxtamaydi.
 */
public interface MarkingCodeGate {

    /**
     * Yakunlashni toʻxtatish kerakmi. Chaqiruvchining tranzaksiyasida, tashqi soʻrovsiz (faqat saqlangan natija boʻyicha).
     *
     * @return toʻxtatish sababi (409 sifatida qaytariladi) yoki boʻsh — davom etish mumkin
     */
    Optional<YuzplusException> blockFinish(long orderId, long branchId);
}
