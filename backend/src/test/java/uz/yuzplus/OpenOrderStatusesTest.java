package uz.yuzplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import org.junit.jupiter.api.Test;

/**
 * Qolgan kredit limiti uch joyda hisoblanadi — buyurtma kredit nazorati (sales {@code Orders}), kontragent kartasi (catalog
 * {@code CounterpartyOverview}) va qarz kartasi (finance {@code Debts}); modullar bir-biriga bogʻlanmasligi uchun ochiq statuslar roʻyxati har birida alohida — bu test ularni teng
 * ushlab turadi.
 */
class OpenOrderStatusesTest {

    private static String constant(String className) throws Exception {
        Field f = Class.forName(className).getDeclaredField("OPEN_STATUSES");
        f.setAccessible(true);
        return (String) f.get(null);
    }

    @Test
    void ordersAndCounterpartyOverviewUseSameOpenStatuses() throws Exception {
        String sales = constant("uz.yuzplus.sales.order.Orders");
        String catalog = constant("uz.yuzplus.catalog.counterparty.CounterpartyOverview");
        assertThat(catalog).isEqualTo(sales);
        assertThat(constant("uz.yuzplus.finance.debt.Debts")).isEqualTo(sales);
        assertThat(sales).contains("'PENDING_APPROVAL'").contains("'LOADING'");
    }
}
