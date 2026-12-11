package uz.yuzplus.shared.docs;

import java.util.Optional;
import java.util.Set;
import uz.yuzplus.shared.security.Actor;

/**
 * CHT-1/2: hujjatni topish — har modul oʻz hujjatlari uchun amalga oshiradi (notification moduli izoh va havola uchun
 * foydalanadi). Natija faqat joriy foydalanuvchi koʻra olsa qaytadi: ruxsat ({@link DocType#viewPermissions()}), filial
 * doirasi va operator zonasi — hujjat moduli qoidasi bilan bir xil. Aks holda — boʻsh.
 */
public interface DocumentDirectory {

    Set<DocType> types();

    Optional<DocRef> find(DocType type, long id, Actor actor);

    /** Hujjat raqami boʻyicha (BY-…, KR-…, KK-…). */
    Optional<DocRef> findByNumber(DocType type, String number, Actor actor);
}
