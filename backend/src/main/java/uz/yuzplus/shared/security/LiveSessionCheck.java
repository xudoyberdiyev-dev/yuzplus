package uz.yuzplus.shared.security;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;

/**
 * Uzoq ochiq turadigan ulanishlar (bildirishnomalar oqimi, SSE) uchun: ulanish ochilgan seans yoki mobil token hali
 * yaroqlimi va xodimning doirasi (rol ruxsatlari versiyasi, filial, holat, login/parol) oʻzgarmaganmi. Oddiy soʻrovlar buni
 * har safar kirish filtrida tekshiradi; ochiq oqim esa qayta soʻrov yubormaydi — shuning uchun davriy, partiya bilan.
 */
public interface LiveSessionCheck {

    /**
     * Obuna paytidagi iz. Xom token saqlanmaydi — faqat uning xeshi.
     *
     * @param sessionId veb-seans id si (mobil ulanishda {@code null})
     * @param tokenHash mobil token xeshi (veb ulanishda {@code null})
     * @param fingerprint xodimning obuna paytidagi doira izi — oʻzgarsa ulanish yopiladi
     */
    record Ticket(long companyId, long employeeId, String sessionId, String tokenHash, String fingerprint) {}

    /** Joriy soʻrovdan (joriy kompaniya kontekstida) iz; xodim topilmasa yoki seans/token yoʻq boʻlsa — boʻsh. */
    Optional<Ticket> capture(HttpServletRequest request, long employeeId);

    /**
     * Endi yaroqsiz izlar: seans oʻchirilgan yoki muddati tugagan, token bekor qilingan, kompaniya toʻxtatilgan, xodim
     * topilmadi yoki doira izi oʻzgargan. Har tur uchun bitta partiyali soʻrov (kompaniya boʻyicha). Baza xatosida — boʻsh.
     */
    Set<Ticket> stale(Collection<Ticket> tickets);
}
