package uz.yuzplus.shared.error;

import java.util.HashSet;
import java.util.Set;

/**
 * Kirishsiz (autentifikatsiyasiz) soʻrov xato yozuvlari chegarasi — JVM ichida, daqiqalik oyna: bir oynada koʻpi bilan {@link #max}
 * ta yozuv va bir xil kalit (metod, yoʻl andozasi, istisno turi) takrori oynada bitta yozuvga birlashadi. Qolganlari
 * yozilmaydi — faqat sanaladi; chaqiruvchi birinchi tashlashda va keyingi oynada jami sonni bir marta logga yozadi.
 * Sof Java (Spring'siz), vaqt tashqaridan beriladi — test uchun.
 */
final class ContextlessErrorLimit {

    static final long WINDOW_MILLIS = 60_000;
    static final int DEFAULT_MAX = 30;

    /**
     * @param record         yozilsinmi
     * @param firstDrop      shu oynadagi birinchi tashlash (logga bir marta ogohlantirish)
     * @param droppedBefore  oldingi oynada tashlanganlar soni (yangi oynaning birinchi chaqiruvida, aks holda 0)
     */
    record Decision(boolean record, boolean firstDrop, long droppedBefore) {}

    private final int max;
    private final Set<String> seen = new HashSet<>();
    private long windowStart = Long.MIN_VALUE;
    private int admitted;
    private long dropped;

    ContextlessErrorLimit(int max) {
        this.max = max;
    }

    synchronized Decision admit(String method, String path, String exception, long nowMillis) {
        long droppedBefore = 0;
        if (windowStart == Long.MIN_VALUE || nowMillis - windowStart >= WINDOW_MILLIS || nowMillis < windowStart) {
            droppedBefore = dropped;
            windowStart = nowMillis;
            admitted = 0;
            dropped = 0;
            seen.clear();
        }
        String key = method + ' ' + path + ' ' + exception;
        if (admitted >= max || seen.contains(key)) {
            dropped++;
            return new Decision(false, dropped == 1, droppedBefore);
        }
        admitted++;
        seen.add(key);
        return new Decision(true, false, droppedBefore);
    }

    /** Test uchun: oynani boshidan boshlash. */
    synchronized void reset() {
        windowStart = Long.MIN_VALUE;
        admitted = 0;
        dropped = 0;
        seen.clear();
    }
}
