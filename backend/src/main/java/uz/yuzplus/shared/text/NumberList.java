package uz.yuzplus.shared.text;

import java.util.List;
import org.springframework.context.support.DefaultMessageSourceResolvable;

/** Xato matnidagi hujjat raqamlari roʻyxati: koʻpi bilan {@value #SHOWN} ta raqam, qolgani «… va yana N ta». */
public final class NumberList {

    static final int SHOWN = 5;

    private NumberList() {}

    /** {@code YuzplusException} oʻrinbosari: qisqa roʻyxat — satr, uzuni — soʻrov tilida ochiladigan {@code list.andMore}. */
    public static Object of(List<String> numbers) {
        if (numbers.size() <= SHOWN) {
            return String.join(", ", numbers);
        }
        // Son satr boʻlib beriladi — MessageFormat lokal boʻyicha guruhlamasin
        return new DefaultMessageSourceResolvable(new String[] {"list.andMore"},
                new Object[] {String.join(", ", numbers.subList(0, SHOWN)), String.valueOf(numbers.size() - SHOWN)});
    }
}
