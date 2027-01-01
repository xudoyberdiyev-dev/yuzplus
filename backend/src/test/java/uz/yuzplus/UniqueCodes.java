package uz.yuzplus;

import java.lang.management.ManagementFactory;
import java.math.BigInteger;
import java.security.SecureRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Testlar uchun noyob kodlar (mahsulot kodi, STIR, telefon, id, nom qoʻshimchasi …) — CI beqarorligi
 * (01.01.2027): tasodifiy 8 xonali kod bitta bazada tugʻilgan kun paradoksi bilan toʻqnashib UNIQUE
 * xatosini berardi.
 *
 * <p>Qiymat = oraliq boshi + P((JVM urugʻi + umumiy hisoblagich) mod kenglik), bu yerda P — oraliq
 * ustidagi oʻzaro bir qiymatli aralashtirish (kenglik bilan oʻzaro tub koʻpaytuvchi). Shuning uchun bir
 * JVM ichida bir oraliqdan olingan qiymatlar oraliq kengligicha chaqiruvgacha TAKRORLANMAYDI, lekin ketma-ket
 * emas (qidiruv testlarida qoʻshni qiymatlar bir-birining prefiksi boʻlib qolmaydi). Urugʻ PID + ishga
 * tushish vaqti + nanoTime + SecureRandom aralashmasi — har JVM (CI shard, qayta ishga tushirish, qayta
 * ishlatiladigan mahalliy baza) boshqa joydan boshlaydi. Oraliq va format chaqiruvchida saqlanadi:
 * {@code nextInt(a, b)} → {@code [a, b)}, xuddi {@code ThreadLocalRandom} kabi. Oqimlar uchun xavfsiz.
 */
public final class UniqueCodes {

    private static final long SEED = seed();
    private static final AtomicLong COUNTER = new AtomicLong();
    private static final BigInteger GOLDEN = new BigInteger("9E3779B97F4A7C15", 16);

    private UniqueCodes() {}

    /** {@code [origin, bound)} oraligʻida noyob butun son. */
    public static int nextInt(int origin, int bound) {
        return (int) nextLong(origin, bound);
    }

    /** {@code [0, bound)} oraligʻida noyob butun son. */
    public static int nextInt(int bound) {
        return (int) nextLong(0, bound);
    }

    /** {@code [0, bound)} oraligʻida noyob son. */
    public static long nextLong(long bound) {
        return nextLong(0, bound);
    }

    /** {@code [origin, bound)} oraligʻida noyob son. */
    public static long nextLong(long origin, long bound) {
        if (origin >= bound || bound - origin <= 0) {
            throw new IllegalArgumentException("notoʻgʻri oraliq: " + origin + " .. " + bound);
        }
        return origin + scatter(bound - origin);
    }

    /**
     * {@code length} ta kichik hex belgi (1..15) — {@code UUID.randomUUID().toString().substring(0, length)}
     * oʻrniga, format oʻsha.
     */
    public static String hex(int length) {
        if (length < 1 || length > 15) {
            throw new IllegalArgumentException("length: " + length);
        }
        String s = Long.toHexString(scatter(1L << (4 * length)));
        return "0".repeat(length - s.length()) + s;
    }

    /** {@code [0, width)} da noyob qiymat: (urugʻ + hisoblagich) mod width ni oʻzaro bir qiymatli aralashtiradi. */
    static long scatter(long width) {
        return permute(Math.floorMod(SEED + COUNTER.getAndIncrement(), width), width);
    }

    /** {@code [0, width)} ustidagi oʻzaro bir qiymatli almashtirish: index → a·index mod width, gcd(a, width) = 1. */
    static long permute(long index, long width) {
        BigInteger w = BigInteger.valueOf(width);
        BigInteger a = GOLDEN.mod(w);
        while (width > 1 && !a.gcd(w).equals(BigInteger.ONE)) {
            a = a.add(BigInteger.ONE).mod(w);
        }
        return a.multiply(BigInteger.valueOf(index)).mod(w).longValueExact();
    }

    private static long seed() {
        long pid = ProcessHandle.current().pid();
        long start = ManagementFactory.getRuntimeMXBean().getStartTime();
        long mixed = new SecureRandom().nextLong() ^ (pid * 0x9E3779B97F4A7C15L) ^ System.nanoTime() ^ start;
        return mixed >>> 2; // hisoblagich qoʻshilganda toʻlib ketmasin
    }
}
