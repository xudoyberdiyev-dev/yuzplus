package uz.yuzplus;

import java.lang.management.ManagementFactory;
import java.math.BigInteger;
import java.security.SecureRandom;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Testlar uchun noyob kodlar (mahsulot kodi, STIR, telefon, id, filial kodi, nom qoʻshimchasi …) — CI
 * beqarorligi (01.01.2027): tasodifiy 8 xonali kod bitta bazada tugʻilgan kun paradoksi bilan toʻqnashib
 * UNIQUE xatosini berardi.
 *
 * <p>Har oraliq <b>kengligi</b> (w = bound − origin) uchun alohida hisoblagich va alohida urugʻ bor:
 * qiymat = origin + P((urugʻ_w + hisoblagich_w) mod w), bu yerda P — [0, w) ustidagi oʻzaro bir qiymatli
 * aralashtirish (w bilan oʻzaro tub koʻpaytuvchi). Kafolat: bir JVM ichida bir xil kenglikdan olingan
 * dastlabki w ta qiymat TAKRORLANMAYDI — boshqa kengliklardagi chaqiruvlar soni bunga taʼsir qilmaydi
 * (masalan, 100 000 ta 8 xonali mahsulot kodi olinishi 9 000 kenglikdagi hujjat raqamlari yoki 65 536
 * kenglikdagi {@code hex(4)} ning takrorlanmasligini buzmaydi). Kengligi bir xil, boshi boshqa oraliqlar
 * bitta hisoblagichni ulashadi (bu faqat ehtiyotkorroq). Kengligi <i>har xil</i>, lekin ustma-ust tushadigan
 * oraliqlar orasida kafolat YOʻQ — bitta ustun uchun doim bir xil oraliqni ishlating.
 *
 * <p>Qiymatlar ketma-ket emas (qidiruv testlarida qoʻshni qiymatlar bir-birining prefiksi boʻlib qolmaydi).
 * Urugʻ PID + ishga tushish vaqti + nanoTime + SecureRandom aralashmasi — har JVM (CI shard, qayta ishga
 * tushirish, qayta ishlatiladigan mahalliy baza) har kenglikda boshqa joydan boshlaydi; turli JVM lar
 * orasida esa farq faqat ehtimoliy. Oraliq va format chaqiruvchida saqlanadi: {@code nextInt(a, b)} →
 * {@code [a, b)}, xuddi {@code ThreadLocalRandom} kabi. Oqimlar uchun xavfsiz.
 */
public final class UniqueCodes {

    private static final BigInteger GOLDEN = new BigInteger("9E3779B97F4A7C15", 16);
    private static final Source DEFAULT = new Source(seed());

    private UniqueCodes() {}

    /** {@code [origin, bound)} oraligʻida noyob butun son. */
    public static int nextInt(int origin, int bound) {
        return (int) nextLong(origin, bound);
    }

    /** {@code [0, bound)} oraligʻida noyob butun son. */
    public static int nextInt(int bound) {
        return (int) nextLong(0, bound);
    }

    /**
     * Noyob mahsulot kodi (8 raqam), toʻgʻridan-toʻgʻri bazaga yozish uchun: server oʻzi tanlaydigan kodlar
     * ({@code Products}, 10 000 000 – 89 999 999) bilan kesishmaydigan oraliqdan. 99 999 999 berilmaydi —
     * testlarda «yoʻq mahsulot» kodi.
     */
    public static String productCode() {
        return String.valueOf(nextInt(90_000_000, 99_999_999));
    }

    /** {@code [0, bound)} oraligʻida noyob son. */
    public static long nextLong(long bound) {
        return nextLong(0, bound);
    }

    /** {@code [origin, bound)} oraligʻida noyob son. */
    public static long nextLong(long origin, long bound) {
        return DEFAULT.nextLong(origin, bound);
    }

    /**
     * {@code length} ta kichik hex belgi (1..15) — {@code UUID.randomUUID().toString().substring(0, length)}
     * oʻrniga, format oʻsha.
     */
    public static String hex(int length) {
        return DEFAULT.hex(length);
    }

    /** {@code length} ta katta lotin harfi A–Z (1..13) — masalan, filial kodi ({@code ^[A-Z]{2,4}$}). */
    public static String letters(int length) {
        return DEFAULT.letters(length);
    }

    /**
     * Mustaqil manba: oʻz urugʻi va kenglik boʻyicha oʻz hisoblagichlari. Testlar umumiy manba
     * hisoblagichlarini sarflamasdan shu nusxada ishlaydi.
     */
    static final class Source {

        private final long seed;
        private final ConcurrentHashMap<Long, Width> widths = new ConcurrentHashMap<>();

        Source(long seed) {
            this.seed = seed;
        }

        long nextLong(long origin, long bound) {
            if (origin >= bound || bound - origin <= 0) {
                throw new IllegalArgumentException("notoʻgʻri oraliq: " + origin + " .. " + bound);
            }
            return origin + scatter(bound - origin);
        }

        String hex(int length) {
            if (length < 1 || length > 15) {
                throw new IllegalArgumentException("length: " + length);
            }
            String s = Long.toHexString(scatter(1L << (4 * length)));
            return "0".repeat(length - s.length()) + s;
        }

        String letters(int length) {
            if (length < 1 || length > 13) {
                throw new IllegalArgumentException("length: " + length);
            }
            long width = 1;
            for (int i = 0; i < length; i++) {
                width *= 26;
            }
            long v = scatter(width);
            char[] out = new char[length];
            for (int i = length - 1; i >= 0; i--) {
                out[i] = (char) ('A' + (int) (v % 26));
                v /= 26;
            }
            return new String(out);
        }

        /** {@code [0, width)} da noyob qiymat: shu kenglikning (urugʻ + hisoblagich) mod width ini aralashtiradi. */
        long scatter(long width) {
            Width w = widths.computeIfAbsent(width, k -> new Width(k, offset(seed, k)));
            long i = Math.floorMod(w.counter.getAndIncrement(), width);
            // (i + offset) mod width — toʻlib ketmaydi
            long shifted = i >= width - w.offset ? i - (width - w.offset) : i + w.offset;
            return w.permute(shifted);
        }
    }

    /** Bitta kenglik holati: urugʻ siljishi, koʻpaytuvchi va hisoblagich. */
    private static final class Width {
        final long offset;
        final BigInteger w;
        final BigInteger a;
        final AtomicLong counter = new AtomicLong();

        Width(long width, long offset) {
            this.offset = offset;
            this.w = BigInteger.valueOf(width);
            this.a = multiplier(width);
        }

        long permute(long index) {
            return a.multiply(BigInteger.valueOf(index)).mod(w).longValueExact();
        }
    }

    /** {@code [0, width)} ustidagi oʻzaro bir qiymatli almashtirish: index → a·index mod width, gcd(a, width) = 1. */
    static long permute(long index, long width) {
        return multiplier(width).multiply(BigInteger.valueOf(index)).mod(BigInteger.valueOf(width)).longValueExact();
    }

    private static BigInteger multiplier(long width) {
        BigInteger w = BigInteger.valueOf(width);
        BigInteger a = GOLDEN.mod(w);
        while (width > 1 && !a.gcd(w).equals(BigInteger.ONE)) {
            a = a.add(BigInteger.ONE).mod(w);
        }
        return a;
    }

    /** Kenglik boʻyicha urugʻ: umumiy urugʻ va kenglikni aralashtirib (splitmix64), {@code [0, width)} ga tushiradi. */
    static long offset(long seed, long width) {
        long z = seed ^ (width * 0x9E3779B97F4A7C15L);
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        z = z ^ (z >>> 31);
        return Math.floorMod(z, width);
    }

    private static long seed() {
        long pid = ProcessHandle.current().pid();
        long start = ManagementFactory.getRuntimeMXBean().getStartTime();
        return new SecureRandom().nextLong() ^ (pid * 0x9E3779B97F4A7C15L) ^ System.nanoTime() ^ start;
    }
}
