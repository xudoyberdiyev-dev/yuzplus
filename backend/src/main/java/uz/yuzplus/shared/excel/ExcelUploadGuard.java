package uz.yuzplus.shared.excel;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.poifs.filesystem.DirectoryNode;
import org.apache.poi.poifs.filesystem.Entry;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.springframework.http.HttpStatus;
import uz.yuzplus.shared.error.YuzplusException;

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
 * <p>Bir vaqtda ochiladigan Excel fayllar soni ham cheklangan ({@link #permit()}).
 * XV-14: eski .xls (OLE2) ataylab qabul qilinadi — SmartUp va yetkazib beruvchilar shu formatda eksport qiladi. U siqilmagan,
 * shuning uchun «zip bomba» xavfi yoʻq: xotira fayl hajmiga mutanosib va multipart chegarasi (20 MB) bilan cheklangan.
 */
public final class ExcelUploadGuard {

    /** Barcha zip yozuvlarining ochilgan umumiy hajmi chegarasi. */
    public static final long MAX_UNPACKED_BYTES = 25L * 1024 * 1024;

    /** POI ({@link ZipSecureFile}) uchun eng kichik siqilish nisbati (siqilgan / ochilgan). */
    public static final double MIN_INFLATE_RATIO = 0.01;

    /** Bir vaqtda ochiq turadigan import fayllari (POI butun faylni xotiraga oladi). */
    static final int MAX_PARALLEL = 2;

    /** Boʻsh oʻrin kutish vaqti; oʻtsa — 429. */
    static final long WAIT_MILLIS = 2_000;

    private static final Semaphore SLOTS = new Semaphore(MAX_PARALLEL, true);
    private static final ThreadLocal<int[]> HELD = new ThreadLocal<>();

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
     * Bitta oqim ichida ichma-ich chaqirish qoʻshimcha oʻrin olmaydi. Oʻrin boʻshamasa — 429 {@code import.busy}.
     */
    public static Permit permit() {
        int[] held = HELD.get();
        if (held == null) {
            boolean ok;
            try {
                ok = SLOTS.tryAcquire(WAIT_MILLIS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                ok = false;
            }
            if (!ok) {
                throw new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "import.busy");
            }
            held = new int[1];
            HELD.set(held);
        }
        held[0]++;
        return new Permit();
    }

    /** {@link #permit()} natijasi; {@link #close()} — oʻrinni boʻshatadi (bir marta). */
    public static final class Permit implements AutoCloseable {
        private boolean closed;

        private Permit() {}

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            int[] held = HELD.get();
            if (held != null && --held[0] == 0) {
                HELD.remove();
                SLOTS.release();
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
