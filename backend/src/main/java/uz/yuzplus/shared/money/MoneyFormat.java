package uz.yuzplus.shared.money;

import java.math.BigDecimal;

/**
 * 100+ pul ko'rinishi: {@code 1 250 000,00} (dizayn tizimi, «Raqamlar, pul, sana»).
 * T8-2 (egasi 08.12.2026): minglar ajratuvchisi — uzilmaydigan bo'sh joy U+00A0 (frontend bilan bir xil belgi).
 */
public final class MoneyFormat {

    /** Minglar ajratuvchisi: U+00A0. */
    public static final char THOUSANDS = '\u00A0';

    private MoneyFormat() {}

    public static String format(Money money) {
        BigDecimal abs = money.amount().abs();
        String plain = abs.toPlainString();
        int dot = plain.indexOf('.');
        String integer = dot < 0 ? plain : plain.substring(0, dot);
        String fraction = dot < 0 ? "00" : plain.substring(dot + 1);

        StringBuilder grouped = new StringBuilder();
        int len = integer.length();
        for (int i = 0; i < len; i++) {
            grouped.append(integer.charAt(i));
            int remaining = len - i - 1;
            if (remaining > 0 && remaining % 3 == 0) {
                grouped.append(THOUSANDS);
            }
        }
        String sign = money.isNegative() ? "-" : "";
        return sign + grouped + "," + fraction;
    }
}
