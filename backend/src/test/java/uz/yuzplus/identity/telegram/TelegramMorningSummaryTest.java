package uz.yuzplus.identity.telegram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import uz.yuzplus.reporting.moneyalert.MoneyAlerts;

/** AI2-3 keyin: «Pul nazorati» boʻlimidagi xato butun ertalabki xulosani toʻxtatmaydi — boʻlim {@code null}, qolgani yuboriladi. */
class TelegramMorningSummaryTest {

    @Test
    void moneySectionErrorYieldsNoSectionInsteadOfFailing() {
        MoneyAlerts alerts = mock(MoneyAlerts.class);
        when(alerts.newSummary(any(), anyInt())).thenThrow(new IllegalStateException("baza xatosi"));
        TelegramMorningSummary morning = new TelegramMorningSummary(null, null, null, null, null, null, alerts);
        assertThat(morning.moneySection(7L)).isNull();
        assertThat(morning.moneySection(null)).isNull();
    }
}
