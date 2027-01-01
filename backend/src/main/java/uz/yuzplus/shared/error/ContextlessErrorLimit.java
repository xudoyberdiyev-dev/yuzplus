package uz.yuzplus.shared.error;

import java.util.HashMap;
import java.util.Map;

/**
 * Kirishsiz (autentifikatsiyasiz) soʻrov xato yozuvlari chegarasi — daqiqalik oyna: bir oynada koʻpi bilan {@link #max} ta
 * turli kalit (metod, yoʻl andozasi, istisno turi) yangi yozuv oladi, bir xil kalit takrori shu yozuvga birlashadi
 * (yozuvning urinishlar sonini — {@code occurrences} — oshiradi). Chegaradan ortiq turli kalitlar oynadagi bitta umumiy
 * «ortiqcha» yozuvga ({@link #OVERFLOW_KEY}) qoʻshiladi — shuning uchun oynada koʻpi bilan {@code max + 1} qator, lekin
 * har bir urinish sanaladi (monitoring {@code SUM(occurrences)} bilan hisoblaydi).
 *
 * <p><b>Chegara har JVM nusxasida alohida</b> (xotirada): bir nechta nusxa ishlasa — har biri oʻz oynasi va chegarasi bilan,
 * jami qatorlar nusxalar soniga koʻpayadi. Dastur qayta ishga tushsa — oyna boshidan.
 *
 * <p>Yozuv id si yozilgandan keyin maʼlum boʻladi: shu orada kelgan takrorlar {@link Slot} da kutadi va {@link #bind} ularni
 * qaytaradi. Sof Java (Spring'siz), vaqt tashqaridan beriladi — test uchun.
 */
final class ContextlessErrorLimit {

    static final long WINDOW_MILLIS = 60_000;
    static final int DEFAULT_MAX = 30;
    /** Chegaradan ortiq turli kalitlar umumiy yozuvi. */
    static final String OVERFLOW_KEY = "*";

    /** Oynadagi bitta kalit yozuvi: id (yozilgach) va id kelguncha yigʻilgan takrorlar. */
    static final class Slot {
        private Long rowId;
        private long pending;
    }

    /**
     * @param insert     yangi yozuv yozilsin ({@code slot} bilan; yozilgach {@link #bind} chaqiriladi)
     * @param overflow   yangi yozuv — chegaradan ortiqlar umumiy yozuvi
     * @param slot       yangi yozuv uchun (aks holda {@code null})
     * @param increment  mavjud yozuv id si — {@code occurrences} ni 1 ga oshirish (yoʻq — {@code null})
     * @param firstDrop  shu oynadagi birinchi birlashtirish/ortiqcha (logga bir marta)
     */
    record Decision(boolean insert, boolean overflow, Slot slot, Long increment, boolean firstDrop) {}

    private final int max;
    private final Map<String, Slot> slots = new HashMap<>();
    private long windowStart = Long.MIN_VALUE;
    private int admitted;
    private long merged;

    ContextlessErrorLimit(int max) {
        this.max = max;
    }

    Decision admit(String method, String path, String exception, long nowMillis) {
        return admit("", method, path, exception, nowMillis);
    }

    /** {@code scope} — yozuv qaysi jurnalga tushishi (kompaniya): turli jurnallar kalitlari birlashmaydi. */
    synchronized Decision admit(String scope, String method, String path, String exception, long nowMillis) {
        if (windowStart == Long.MIN_VALUE || nowMillis - windowStart >= WINDOW_MILLIS || nowMillis < windowStart) {
            windowStart = nowMillis;
            admitted = 0;
            merged = 0;
            slots.clear();
        }
        String key = scope + ' ' + method + ' ' + path + ' ' + exception;
        boolean overflow = !slots.containsKey(key) && admitted >= max;
        if (overflow) {
            key = scope + ' ' + OVERFLOW_KEY;
        }
        Slot s = slots.get(key);
        if (s == null) {
            s = new Slot();
            slots.put(key, s);
            if (!overflow) {
                admitted++;
            }
            return new Decision(true, overflow, s, null, overflow && ++merged == 1);
        }
        boolean first = ++merged == 1;
        if (s.rowId != null) {
            return new Decision(false, false, null, s.rowId, first);
        }
        s.pending++;
        return new Decision(false, false, null, null, first);
    }

    /** Yozuv yozildi: id ni eslab qoladi va shu orada kutgan takrorlar sonini qaytaradi (ularni yozuvga qoʻshish kerak). */
    synchronized long bind(Slot slot, long rowId) {
        slot.rowId = rowId;
        long p = slot.pending;
        slot.pending = 0;
        return p;
    }

    /** Test uchun: oynani boshidan boshlash. */
    synchronized void reset() {
        windowStart = Long.MIN_VALUE;
        admitted = 0;
        merged = 0;
        slots.clear();
    }
}
