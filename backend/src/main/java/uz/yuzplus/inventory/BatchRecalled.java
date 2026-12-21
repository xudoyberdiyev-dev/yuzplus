package uz.yuzplus.inventory;

import java.util.List;

/**
 * TK-4/2: seriya qaytarib olindi (rekolkatsiya hujjati yaratildi) — shu tranzaksiya ichida (sinxron {@code @EventListener}) eʼlon
 * qilinadi. {@code released} — boʻshatilgan faol zahiralar (hujjat boʻyicha): savdo moduli buyurtmalarga «Muammo» yozadi.
 */
public record BatchRecalled(long recallId, String number, String product, String series, long employeeId, List<ReleasedDoc> released) {

    /** Zahirasi boʻshatilgan hujjat (masalan, buyurtma «BY»). */
    public record ReleasedDoc(String docType, long docId, String docNumber, int qty) {}
}
