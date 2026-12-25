package uz.yuzplus.shared.money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.Optional;

/**
 * So'mdagi pul miqdori, doim 2 kasr xona (tiyin) bilan, yaxlitlash HALF_UP.
 * float/double hech qachon ishlatilmaydi (SPEC 11-bo'lim, 2-qoida).
 */
public record Money(BigDecimal amount) implements Comparable<Money> {

    public static final int SCALE = 2;
    public static final RoundingMode ROUNDING = RoundingMode.HALF_UP;
    public static final Money ZERO = new Money(BigDecimal.ZERO);

    /**
     * Bazadagi pul ustuni {@code NUMERIC(18,2)}: butun qismi koʻpi bilan 16 xona, ya'ni |summa| &lt; 10^16.
     * Kiritilgan summa shundan katta boʻlsa — bazaga yozib boʻlmaydi (overflow), shuning uchun oldinroq rad etiladi.
     */
    public static final BigDecimal LIMIT = BigDecimal.TEN.pow(16);

    /** {@link #of(String)} qabul qiladigan shkala chegarasi (|scale|); bazadagi hisoblangan qiymatlar (AVG va h.k.) undan kichik. */
    static final int MAX_INPUT_SCALE = 32;

    /** Kiritilgan summa {@link #LIMIT} dan katta (bazaga sigʻmaydi). {@link NumberFormatException} — mavjud «notoʻgʻri summa» ushlagichlari uchun. */
    public static final class OutOfRange extends NumberFormatException {
        private static final long serialVersionUID = 1L;

        public OutOfRange(String value) {
            super("Summa NUMERIC(18,2) ga sigʻmaydi: " + (value.length() > 40 ? value.substring(0, 40) + "…" : value));
        }
    }

    public Money {
        Objects.requireNonNull(amount, "amount");
        amount = amount.setScale(SCALE, ROUNDING);
    }

    /**
     * Matndan (API kiritmasi yoki bazadan oʻqilgan qiymat). Natija {@code NUMERIC(18,2)} ga sigʻmasa —
     * {@link OutOfRange} (u {@link NumberFormatException}, ya'ni «notoʻgʻri summa» sifatida ushlanadi).
     */
    public static Money of(String amount) {
        BigDecimal v = new BigDecimal(amount);
        // Kasr xonalar (daraja) soni ham cheklangan: yaxlitlash shkala bilan mutanosib ish qiladi.
        if (Math.abs(v.scale()) > MAX_INPUT_SCALE) {
            throw new OutOfRange(amount);
        }
        // Avval xom qiymat (setScale «1E999999999» da ulkan son yasamasin), keyin yaxlitlangan (9999999999999999,995 → 10^16).
        if (v.abs().compareTo(LIMIT) >= 0) {
            throw new OutOfRange(amount);
        }
        Money m = new Money(v);
        if (!m.fitsColumn()) {
            throw new OutOfRange(amount);
        }
        return m;
    }

    /**
     * Bazadan oʻqilgan yoki hisoblangan qiymat (hisobot yigʻindisi, SUM) — chegarasiz: koʻp qatorlar yigʻindisi
     * {@link #LIMIT} dan oshishi mumkin, uni rad etish GET hisobotni 400 bilan yiqitardi. Kiritma uchun — {@link #of(String)}
     * yoki {@link #parseInput(String)}.
     */
    public static Money ofStored(String amount) {
        return new Money(new BigDecimal(amount));
    }

    /** Kiritma shakli: faqat ASCII raqamlar, ixtiyoriy minus va kasr qismi. */
    private static final java.util.regex.Pattern INPUT = java.util.regex.Pattern.compile("-?[0-9]+(\\.[0-9]+)?");

    /**
     * Foydalanuvchi kiritgan summa (qatʼiy): boʻsh joy/U+00A0 olib tashlanadi, vergul — kasr ajratgich; koʻpi bilan 2 kasr xona
     * (yaxlitlanmaydi — «1,005» xato), |summa| &lt; 10^16. Ishora tekshirilmaydi (chaqiruvchi tekshiradi). Notoʻgʻri boʻlsa — boʻsh.
     */
    public static Optional<Money> parseInput(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String s = raw.strip().replaceAll("[\\s\u00A0]", "").replace(',', '.');
        if (s.isEmpty() || s.length() > 40 || !INPUT.matcher(s).matches()) {
            return Optional.empty();
        }
        BigDecimal v;
        try {
            v = new BigDecimal(s);
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
        if (v.abs().compareTo(LIMIT) >= 0 || v.stripTrailingZeros().scale() > SCALE) {
            return Optional.empty();
        }
        return Optional.of(new Money(v));
    }

    /** Summa bazadagi {@code NUMERIC(18,2)} ustuniga sigʻadimi (|summa| &lt; 10^16). */
    public boolean fitsColumn() {
        return amount.abs().compareTo(LIMIT) < 0;
    }

    public static Money of(long soum) {
        return new Money(BigDecimal.valueOf(soum));
    }

    public Money plus(Money other) {
        return new Money(amount.add(other.amount));
    }

    public Money minus(Money other) {
        return new Money(amount.subtract(other.amount));
    }

    /** Miqdorga ko'paytirish (miqdor butun son). */
    public Money times(long quantity) {
        return new Money(amount.multiply(BigDecimal.valueOf(quantity)));
    }

    /**
     * KS5: kasr miqdorga koʻpaytirish. {@code quantity} — bazadagi butun «kichik birlik» (haqiqiy × 10^{@code qtyScale}),
     * masalan 1,250 kg = 1250 (scale 3). Summa = narx × quantity / 10^scale, bitta yaxlitlash HALF_UP (tiyingacha).
     * scale 0 boʻlsa — {@link #times(long)} bilan bir xil.
     */
    public Money times(long quantity, int qtyScale) {
        if (qtyScale < 0 || qtyScale > 3) {
            throw new IllegalArgumentException("qtyScale 0..3: " + qtyScale);
        }
        return new Money(amount.multiply(BigDecimal.valueOf(quantity, qtyScale)));
    }

    public boolean isNegative() {
        return amount.signum() < 0;
    }

    public boolean isPositive() {
        return amount.signum() > 0;
    }

    public boolean isZero() {
        return amount.signum() == 0;
    }

    @Override
    public int compareTo(Money other) {
        return amount.compareTo(other.amount);
    }

    /** Ko'rinish formati: {@code 1.250.000,00} — minglar nuqta, tiyin vergul. */
    public String format() {
        return MoneyFormat.format(this);
    }

    @Override
    public String toString() {
        return amount.toPlainString();
    }
}
