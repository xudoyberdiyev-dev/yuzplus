package uz.yuzplus.inventory;

import java.util.List;

/**
 * TK-4/2: seriya qaytarib olindi (rekolkatsiya hujjati yaratildi) — shu tranzaksiya ichida (sinxron {@code @EventListener}) eʼlon
 * qilinadi. {@code released} — boʻshatilgan faol zahiralar (hujjat boʻyicha); {@code batchIds} — bloklangan partiyalar (yigʻib
 * boʻlingan, hali joʻnatilmagan buyurtmalarni topish uchun). Savdo moduli buyurtmalarga «Muammo» yozadi.
 */
public record BatchRecalled(long recallId, String number, String product, String series, long employeeId, List<Long> batchIds,
        List<ReleasedDoc> released) {

    /** Zahirasi boʻshatilgan hujjat (masalan, buyurtma «BY»). */
    public record ReleasedDoc(String docType, long docId, String docNumber, int qty) {}

    /**
     * Rekolkatsiya boshlanishi — qoldiq satrlari qulflanishidan OLDIN eʼlon qilinadi: savdo moduli shu partiyalarga bogʻliq
     * buyurtmalarni id tartibida qulflaydi (yigʻish/tahrir bilan bir xil «buyurtma → qoldiq» tartibi — deadlock boʻlmasin).
     */
    public record Starting(List<Long> batchIds) {}
}
