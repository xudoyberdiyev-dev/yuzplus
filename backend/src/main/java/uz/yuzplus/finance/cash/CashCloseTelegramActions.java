package uz.yuzplus.finance.cash;

import org.springframework.stereotype.Component;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.Authorities;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.telegram.TelegramCashCloseActions;

/** Q12-3: Telegram tugmalari — kassa kunini yopishni tasdiqlash / rad etish joriy xodim (bogʻlangan Telegram) nomidan. */
@Component
class CashCloseTelegramActions implements TelegramCashCloseActions {

    private final DayCloses closes;
    private final CurrentActor currentActor;

    CashCloseTelegramActions(DayCloses closes, CurrentActor currentActor) {
        this.closes = closes;
        this.currentActor = currentActor;
    }

    private Actor actor() {
        Actor a = currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
        if (!Authorities.has(DayCloses.APPROVE)) {
            throw YuzplusException.forbidden("telegram.forbidden");
        }
        return a;
    }

    @Override
    public void approve(long closeId) {
        closes.approve(actor(), closeId);
    }

    @Override
    public void reject(long closeId, String reason) {
        closes.reject(actor(), closeId, reason);
    }

    @Override
    public String label(long closeId) {
        return closes.label(closeId);
    }
}
