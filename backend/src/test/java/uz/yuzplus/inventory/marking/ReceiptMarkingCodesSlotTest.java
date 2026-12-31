package uz.yuzplus.inventory.marking;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** MK1: kod partiyasi — avval asosiy partiya, toʻlgach bonus («-B») partiya; har partiyada kodlar soni donalaridan oshmaydi. */
class ReceiptMarkingCodesSlotTest {

    private static ReceiptMarkingCodes.Line line(int no, long batch, long paid, Long bonusBatch, long bonus) {
        return new ReceiptMarkingCodes.Line(no, 1L, "Dori", "P-" + no, batch, paid + bonus, true, paid, bonusBatch, bonus);
    }

    private static Long pick(List<ReceiptMarkingCodes.Line> lines, Map<Long, Long> have) {
        return ReceiptMarkingCodes.pickSlot(lines, have).map(ReceiptMarkingCodes.Slot::batchId).orElse(null);
    }

    @Test
    void paidBatchFirstThenBonusBatchThenFull() {
        List<ReceiptMarkingCodes.Line> lines = List.of(line(1, 10L, 10, 11L, 1));
        Map<Long, Long> have = new HashMap<>();
        for (int i = 0; i < 10; i++) {
            assertThat(pick(lines, have)).isEqualTo(10L);
            have.merge(10L, 1L, Long::sum);
        }
        assertThat(pick(lines, have)).isEqualTo(11L);
        have.merge(11L, 1L, Long::sum);
        assertThat(pick(lines, have)).isNull();
    }

    @Test
    void freedPaidSlotIsReusedBeforeBonus() {
        List<ReceiptMarkingCodes.Line> lines = List.of(line(1, 10L, 2, 11L, 1));
        // Bonus partiyada bitta kod bor, asosiy partiyada bitta joy boʻshagan (kod olib tashlangan)
        assertThat(pick(lines, new HashMap<>(Map.of(10L, 1L, 11L, 1L)))).isEqualTo(10L);
    }

    @Test
    void allPaidBatchesOfProductBeforeAnyBonusBatch() {
        List<ReceiptMarkingCodes.Line> lines = List.of(line(1, 10L, 1, 11L, 1), line(2, 20L, 1, 21L, 1));
        assertThat(pick(lines, new HashMap<>(Map.of(10L, 1L)))).isEqualTo(20L);
        assertThat(pick(lines, new HashMap<>(Map.of(10L, 1L, 20L, 1L)))).isEqualTo(11L);
        assertThat(pick(lines, new HashMap<>(Map.of(10L, 1L, 20L, 1L, 11L, 1L)))).isEqualTo(21L);
    }

    @Test
    void receiptFromBonusBalanceKeepsAllUnitsInOneBatch() {
        // Bonus balans hisobidan kirim: alohida bonus partiya yoʻq — 3 + 2 dona bitta partiyada
        List<ReceiptMarkingCodes.Line> lines = List.of(line(1, 10L, 3, null, 2));
        assertThat(lines.getFirst().paidCapacity()).isEqualTo(5);
        assertThat(pick(lines, new HashMap<>(Map.of(10L, 4L)))).isEqualTo(10L);
        assertThat(pick(lines, new HashMap<>(Map.of(10L, 5L)))).isNull();
    }

    @Test
    void onlyBonusArrivedGoesToBonusBatch() {
        // Pullik dona kelmadi (0), bonus 2 — kod faqat bonus partiyaga
        List<ReceiptMarkingCodes.Line> lines = List.of(new ReceiptMarkingCodes.Line(1, 1L, "Dori", "P", null, 2, true, 0, 11L, 2));
        assertThat(pick(lines, new HashMap<>())).isEqualTo(11L);
    }
}
