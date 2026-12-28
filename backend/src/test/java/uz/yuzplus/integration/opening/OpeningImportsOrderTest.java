package uz.yuzplus.integration.opening;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import uz.yuzplus.integration.opening.OpeningImportModels.Section;
import uz.yuzplus.integration.opening.OpeningImports.OrderKey;

/** BQ koʻchirish: hujjatlar yaratish / oʻtkazish tartibi kirish tartibiga bogʻliq emas (qulflar har doim bir xil tartibda). */
class OpeningImportsOrderTest {

    private static final List<OrderKey> EXPECTED = List.of(
            new OrderKey(Section.GOODS, 1, 10),
            new OrderKey(Section.GOODS, 1, 11),
            new OrderKey(Section.GOODS, 2, 5),
            new OrderKey(Section.MONEY, 1, 0),
            new OrderKey(Section.MONEY, 2, 0),
            new OrderKey(Section.CUSTOMER_DEBT, 1, 0),
            new OrderKey(Section.CUSTOMER_DEBT, 3, 0),
            new OrderKey(Section.SUPPLIER_DEBT, 1, 0),
            new OrderKey(Section.SUPPLIER_DEBT, 2, 0));

    @Test
    void anyInputOrderGivesSameOrder() {
        Random rnd = new Random(42);
        for (int i = 0; i < 200; i++) {
            List<OrderKey> shuffled = new ArrayList<>(EXPECTED);
            Collections.shuffle(shuffled, rnd);
            shuffled.sort(OpeningImports.ORDER);
            assertThat(shuffled).isEqualTo(EXPECTED);
        }
    }

    /** Qulf tartibi: tovar → pul → qarz (qarz jurnali qulfi eng oxirida). */
    @Test
    void goodsThenMoneyThenDebts() {
        assertThat(OpeningImports.rank(Section.GOODS)).isLessThan(OpeningImports.rank(Section.MONEY));
        assertThat(OpeningImports.rank(Section.MONEY)).isLessThan(OpeningImports.rank(Section.CUSTOMER_DEBT));
        assertThat(OpeningImports.rank(Section.CUSTOMER_DEBT)).isLessThan(OpeningImports.rank(Section.SUPPLIER_DEBT));
    }
}
