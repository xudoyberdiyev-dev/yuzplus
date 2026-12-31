package uz.yuzplus.shared.excel;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.poifs.filesystem.DirectoryNode;
import org.apache.poi.poifs.filesystem.Entry;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.springframework.http.HttpStatus;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * Yuklangan .xlsx faylni Apache POI ga berishdan oldin ochilgan hajmini tekshiradi.
 *
 * <p>POI .xlsx ni to'liq xotiraga (DOM) o'qiydi: 20 MB siqilgan fayl ichida yuzlab MB XML bo'lishi
 * mumkin (masalan, 2 mln qatorli varaq yoki «zip bomba») — bitta shunday yuklash butun backend xotirasini
 * (heap 1,5 GB) tugatib, barcha foydalanuvchilar uchun xizmatni to'xtatadi (S1 audit). Haqiqiy importlar
 * (≤ 20 000 qator) bu chegaradan ancha kichik.
 *
 * <p>OLE2 fayl faqat oddiy .xls boʻlsa oʻtadi; ichida .xlsx paketi boʻlsa — {@code import.unreadable}.
 * Boshqa fayl (.csv, buzilgan fayl) — o'zgartirmay qaytariladi, xatoni POI beradi. Zip sarlavhali, lekin
 * o'qib bo'lmaydigan fayl — {@link IOException} (chaqiruvchi «faylni o'qib bo'lmadi» deydi).
 *
 * <p>Bir vaqtda ochiladigan Excel fayllar soni ham cheklangan ({@link #permit()}): butun server boʻyicha
 * {@value #MAX_PARALLEL} ta, bitta kompaniyaga {@value #MAX_PER_COMPANY} ta — bitta kompaniya barcha oʻrinlarni band qilib,
 * boshqa kompaniyalar importini toʻxtata olmaydi.
 * XV-14: eski .xls (OLE2) ataylab qabul qilinadi — SmartUp va yetkazib beruvchilar shu formatda eksport qiladi. U siqilmagan,
 * shuning uchun «zip bomba» xavfi yoʻq: xotira fayl hajmiga mutanosib va multipart chegarasi (20 MB) bilan cheklangan.
 */
public final class ExcelUploadGuard {

    /** Barcha zip yozuvlarining ochilgan umumiy hajmi chegarasi. */
    public static final long MAX_UNPACKED_BYTES = 25L * 1024 * 1024;

    /** POI ({@link ZipSecureFile}) uchun eng kichik siqilish nisbati (siqilgan / ochilgan). */
    public static final double MIN_INFLATE_RATIO = 0.01;

    /** Bir vaqtda ochiq turadigan import fayllari (POI butun faylni xotiraga oladi) — butun server boʻyicha. */
    static final int MAX_PARALLEL = 2;

    /** Bitta kompaniya bir vaqtda egallay oladigan oʻrinlar. */
    static final int MAX_PER_COMPANY = 1;

    /** Boʻsh oʻrin kutish vaqti; oʻtsa — 429. */
    static final long WAIT_MILLIS = 2_000;

    /** Kompaniya konteksti yoʻq oqimlar (fon ishlari, testlar) uchun alohida kalit. */
    static final String NO_COMPANY = "none";

    private static final ReentrantLock LOCK = new ReentrantLock(true);
    private static final Condition FREED = LOCK.newCondition();
    /** Band oʻrinlar soni ({@link #LOCK} ostida). */
    private static int inUse;
    /** Kompaniya kaliti → band oʻrinlar; 0 ga tushsa yozuv oʻchiriladi ({@link #LOCK} ostida). */
    private static final Map<String, Integer> BY_COMPANY = new HashMap<>();

    /**
     * Oqim ushlab turgan oʻrin: ichma-ich chaqiruvlar soni va oʻrin olingan kompaniya kaliti.
     * {@code depth} ni faqat egasi (oʻrinni olgan oqim) oʻzgartiradi; {@code released} — {@link #LOCK} ostida.
     */
    private static final class Held {
        private final String company;
        private int depth;
        /** Oʻrin boʻshatilgan (masalan, ruxsat boshqa oqimda yopilgan) — qayta boʻshatilmaydi. */
        private boolean released;

        private Held(String company) {
            this.company = company;
        }
    }

    private static final ThreadLocal<Held> HELD = new ThreadLocal<>();

    static {
        applyPoiLimits();
    }

    /** Zip ichidagi yozuvlar soni chegarasi (oddiy .xlsx da o'nlab). */
    public static final int MAX_ENTRIES = 2_000;

    private ExcelUploadGuard() {}

    /** POI ning oʻz zip himoyasi: bitta yozuvning ochilgan hajmi va siqilish nisbati. Ilova ishga tushganda ham chaqiriladi. */
    public static void applyPoiLimits() {
        ZipSecureFile.setMaxEntrySize(MAX_UNPACKED_BYTES);
        ZipSecureFile.setMinInflateRatio(MIN_INFLATE_RATIO);
    }

    /**
     * Import faylini ochish uchun oʻrin: {@code try (ExcelUploadGuard.Permit _ = ExcelUploadGuard.permit(); Workbook wb = …)}.
     * Bitta oqim ichida ichma-ich chaqirish qoʻshimcha oʻrin olmaydi. Server yoki joriy kompaniya oʻrni
     * {@value #WAIT_MILLIS} ms ichida boʻshamasa — 429 {@code import.busy}.
     *
     * <p>Ichma-ich chaqiruvda kompaniya almashsa (masalan, ichkarida {@code TenantContext.callAs}) — yangi oʻrin
     * olinmaydi: ish tashqi chaqiruv olgan kompaniya oʻrnida davom etadi.
     *
     * <p>Ruxsat uni olgan oqimda yopilishi shart; boshqa oqimda yopilsa — oʻrin baribir boʻshatiladi va
     * {@link IllegalStateException}. Asl oqimdagi keyingi {@code permit()} boʻshatilgan oʻrinni aniqlab, yangisini oladi.
     */
    public static Permit permit() {
        Held held = HELD.get();
        if (held != null && isReleased(held)) {
            HELD.remove();
            held = null;
        }
        if (held == null) {
            String company = companyKey();
            if (!acquire(company)) {
                throw new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "import.busy");
            }
            held = new Held(company);
            HELD.set(held);
        }
        held.depth++;
        return new Permit(held, Thread.currentThread());
    }

    private static boolean isReleased(Held held) {
        LOCK.lock();
        try {
            return held.released;
        } finally {
            LOCK.unlock();
        }
    }

    private static String companyKey() {
        return TenantContext.current().map(t -> "c" + t.companyId()).orElse(NO_COMPANY);
    }

    private static boolean acquire(String company) {
        long remaining = TimeUnit.MILLISECONDS.toNanos(WAIT_MILLIS);
        try {
            LOCK.lockInterruptibly();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        try {
            while (inUse >= MAX_PARALLEL || BY_COMPANY.getOrDefault(company, 0) >= MAX_PER_COMPANY) {
                if (remaining <= 0) {
                    return false;
                }
                remaining = FREED.awaitNanos(remaining);
            }
            inUse++;
            BY_COMPANY.merge(company, 1, Integer::sum);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            LOCK.unlock();
        }
    }

    /** Oʻrinni bir marta boʻshatadi ({@code held.released} bilan takroriy boʻshatishdan himoya). */
    private static void release(Held held) {
        LOCK.lock();
        try {
            if (held.released) {
                return;
            }
            held.released = true;
            inUse--;
            BY_COMPANY.computeIfPresent(held.company, (k, n) -> n <= 1 ? null : n - 1);
            FREED.signalAll();
        } finally {
            LOCK.unlock();
        }
    }

    /** Test uchun: band oʻrinlar soni. */
    static int inUse() {
        LOCK.lock();
        try {
            return inUse;
        } finally {
            LOCK.unlock();
        }
    }

    /** Test uchun: oʻrin ushlab turgan kompaniya kalitlari soni (0 boʻlsa oqish yoʻq). */
    static int busyCompanies() {
        LOCK.lock();
        try {
            return BY_COMPANY.size();
        } finally {
            LOCK.unlock();
        }
    }

    /**
     * {@link #permit()} natijasi; {@link #close()} — oʻrinni boʻshatadi (bir marta). Oʻz {@link Held} i va
     * yaratgan oqimni saqlaydi: boshqa oqimda yopilsa ham oʻrin oqib ketmaydi.
     */
    public static final class Permit implements AutoCloseable {
        private final Held held;
        private final Thread owner;
        private boolean closed;

        private Permit(Held held, Thread owner) {
            this.held = held;
            this.owner = owner;
        }

        /**
         * @throws IllegalStateException ruxsat uni olgan oqimda yopilmasa (oʻrin baribir boʻshatiladi)
         */
        @Override
        public synchronized void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (Thread.currentThread() != owner) {
                // asl oqimning ThreadLocal'ini bu yerdan tozalab boʻlmaydi — held.released orqali
                // keyingi permit() buzilgan holatni aniqlab, yangi oʻrin oladi
                release(held);
                throw new IllegalStateException("ExcelUploadGuard.Permit boshqa oqimda yopildi: " + owner.getName());
            }
            if (--held.depth == 0 || isReleased(held)) {
                if (HELD.get() == held) {
                    HELD.remove();
                }
                release(held);
            }
        }
    }

    /**
     * Oqimni to'liq o'qiydi, .xlsx bo'lsa ochilgan hajmini haqiqiy ochib sanaydi (sarlavhadagi hajmga
     * ishonmaydi) va o'qish uchun yangi oqim qaytaradi.
     *
     * @throws YuzplusException {@code import.tooLarge} — chegaradan oshsa
     * @throws IOException zip sarlavhali, lekin oʻqib boʻlmaydigan fayl
     */
    public static InputStream check(InputStream in) throws IOException {
        byte[] data = in.readAllBytes();
        if (isZip(data)) {
            checkUnpacked(data);
        } else if (isOle2(data)) {
            checkOle2(data);
        }
        return new ByteArrayInputStream(data);
    }

    private static boolean isZip(byte[] data) {
        return data.length >= 4 && data[0] == 'P' && data[1] == 'K' && data[2] == 3 && data[3] == 4;
    }

    /** OLE2 ichidagi .xlsx paketi (shifrlangan yoki joylangan) — faqat oddiy .xls qabul qilinadi. */
    private static final Set<String> OLE2_PACKAGE_ENTRIES = Set.of("encryptedpackage", "encryptioninfo", "package");

    private static boolean isOle2(byte[] data) {
        return data.length >= 8
                && (data[0] & 0xFF) == 0xD0
                && (data[1] & 0xFF) == 0xCF
                && (data[2] & 0xFF) == 0x11
                && (data[3] & 0xFF) == 0xE0
                && (data[4] & 0xFF) == 0xA1
                && (data[5] & 0xFF) == 0xB1
                && (data[6] & 0xFF) == 0x1A
                && (data[7] & 0xFF) == 0xE1;
    }

    private static void checkOle2(byte[] data) throws IOException {
        try (POIFSFileSystem fs = new POIFSFileSystem(new ByteArrayInputStream(data))) {
            DirectoryNode root = fs.getRoot();
            for (Entry entry : root) {
                if (OLE2_PACKAGE_ENTRIES.contains(entry.getName().toLowerCase(Locale.ROOT))) {
                    throw YuzplusException.badRequest("import.unreadable");
                }
            }
        } catch (RuntimeException e) {
            if (e instanceof YuzplusException) {
                throw e;
            }
            throw new IOException(e);
        }
    }

    private static void checkUnpacked(byte[] data) throws IOException {
        long total = 0;
        int entries = 0;
        byte[] buf = new byte[64 * 1024];
        // POI .xlsx oqimini aynan shu o'quvchi bilan (mahalliy sarlavhalar bo'yicha) ochadi — o'qilgani sanaladi.
        try (ZipArchiveInputStream zip = new ZipArchiveInputStream(new ByteArrayInputStream(data))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (++entries > MAX_ENTRIES) {
                    throw tooLarge();
                }
                if (entry.isDirectory()) {
                    continue;
                }
                int n;
                while ((n = zip.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_UNPACKED_BYTES) {
                        throw tooLarge();
                    }
                }
            }
        }
    }

    private static YuzplusException tooLarge() {
        return YuzplusException.badRequest("import.tooLarge", MAX_UNPACKED_BYTES / (1024 * 1024));
    }
}
