package uz.yuzplus.sales;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import uz.yuzplus.shared.security.Actor;

/**
 * INT-1: buyurtmaning faol markirovka kodlari — sales modulining ochiq API’si (integration moduli Asl Belgisida tekshirish uchun
 * oʻqiydi). Faqat oʻqish; filial doirasi shu yerda tekshiriladi (chaqiruvchiga ochiq boʻlmagan filial buyurtmasi — boʻsh).
 */
public interface OrderMarkCodes {

    /** Kod turi: UNIT — dona (01+21), AGGREGATE — quti SSCC (00), BOX — eski «Q» kodlar (91). */
    enum Kind { UNIT, AGGREGATE, BOX }

    /**
     * @param code Asl Belgisiga yuboriladigan koʻrinish: dona — {@code 01<GTIN>21<seriya>} (kripto-dumsiz), quti — {@code 00<SSCC>}
     * @param productGtins mahsulot kartasidagi shtrix-kodlardan chiqqan GTIN-14 lar (boʻsh boʻlishi mumkin)
     */
    record MarkedCode(long markId, String code, String gtin, String serial, Kind kind, long productId, String productName,
            Set<String> productGtins) {}

    record OrderCodes(long orderId, String number, long branchId, List<MarkedCode> codes) {}

    /**
     * Kodning tashqi xizmatga yuboriladigan va javob bilan solishtiriladigan koʻrinishi: qavslar olib tashlanadi, GS (0x1D) dan
     * keyingi kripto-dum kesiladi. Soʻrov ham, javob ham shu bilan normallanadi — aks holda eski «Q» kodlar javobga mos kelmaydi.
     */
    static String normalize(String code) {
        String s = code.replace("(", "").replace(")", "");
        int gs = s.indexOf('\u001d');
        return (gs >= 0 ? s.substring(0, gs) : s).trim();
    }

    /** Buyurtmaning faol (ACTIVE) kodlari id tartibida; buyurtma topilmasa yoki filial ochiq boʻlmasa — boʻsh. */
    Optional<OrderCodes> active(Actor actor, long orderId);

    /** Faol kodlar id’lari (oʻsish tartibida) — ichki tekshiruvlar uchun (masalan {@link MarkingCodeGate}); filial chaqiruvchida tekshirilgan. */
    List<Long> activeMarkIds(long orderId);
}
