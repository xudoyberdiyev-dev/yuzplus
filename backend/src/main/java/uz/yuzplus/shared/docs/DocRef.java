package uz.yuzplus.shared.docs;

import java.time.Instant;
import java.util.List;

/**
 * CHT-1/2: hujjat qisqa maʼlumoti (izohlar va hujjat havolasi kartochkasi uchun).
 *
 * @param title       mijoz / taʼminotchi nomi
 * @param amount      summa (oddiy satr, masalan {@code 18400000.00}); yoʻq — {@code null}
 * @param status      holat kodi (hujjat moduli enum nomi); mijozda {@code null}
 * @param statusSince holat qachondan beri; yoʻq — {@code null}
 * @param branchId    hujjat filiali; mijozda {@code null}
 * @param owners      hujjat «egalari» — yangi izoh bildirishnomasi oladiganlar (yaratuvchi, masʼul)
 */
public record DocRef(DocType type, long id, String number, String title, String amount, String status, Instant statusSince,
        Long branchId, List<Long> owners) {

    public DocRef {
        owners = owners == null ? List.of() : List.copyOf(owners);
    }
}
