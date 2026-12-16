package uz.yuzplus.reporting.avgsales;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class OrderListSheetsTest {

    @Test
    void groupsBySupplierSortedWithNoSupplierLast() {
        List<String[]> items = List.of(
                new String[] {"Paratsetamol", "Nika Pharm"},
                new String[] {"Analgin", null},
                new String[] {"Ketorol", "Grand Pharm"},
                new String[] {"Ibuprofen", "Nika Pharm"},
                new String[] {"Sitramon", " "});
        Map<String, List<String[]>> g = OrderListSheets.group(items, x -> x[1]);
        assertThat(g.keySet()).containsExactly("Grand Pharm", "Nika Pharm", "Taʼminotchisiz");
        assertThat(g.get("Nika Pharm").stream().map(x -> x[0]).toList()).containsExactly("Paratsetamol", "Ibuprofen");
        assertThat(g.get("Taʼminotchisiz")).hasSize(2);
    }

    @Test
    void emptyInputGivesNoSheets() {
        assertThat(OrderListSheets.group(List.<String>of(), x -> x)).isEmpty();
    }

    @Test
    void safeNameStripsForbiddenCharsAndTruncates() {
        assertThat(OrderListSheets.safe("A/B:C*D?[E]\\F")).isEqualTo("A B C D E F");
        assertThat(OrderListSheets.safe("'Dori'")).isEqualTo("Dori");
        assertThat(OrderListSheets.safe("::")).isEqualTo(OrderListSheets.NO_SUPPLIER);
        assertThat(OrderListSheets.safe("x".repeat(40))).hasSize(31);
    }

    @Test
    void uniqueNamesAreCaseInsensitiveAndFit31() {
        Set<String> used = new HashSet<>();
        assertThat(OrderListSheets.unique("Dori", used)).isEqualTo("Dori");
        assertThat(OrderListSheets.unique("DORI", used)).isEqualTo("DORI (2)");
        String longName = "y".repeat(31);
        assertThat(OrderListSheets.unique(longName, used)).isEqualTo(longName);
        String second = OrderListSheets.unique(longName, used);
        assertThat(second).hasSize(31).endsWith(" (2)");
        // Bir xil nomga olib keladigan ikki xil taʼminotchi (/ va : farqi) — alohida varaqlar
        Map<String, List<String>> g = OrderListSheets.group(Arrays.asList("A/B", "A:B"), x -> x);
        assertThat(g.keySet()).containsExactly("A B", "A B (2)");
    }
}
