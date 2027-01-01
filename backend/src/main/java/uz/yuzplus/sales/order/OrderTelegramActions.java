package uz.yuzplus.sales.order;

import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.telegram.TelegramOrderActions;

/** V5-5: Telegram tugmalari — buyurtmani tasdiqlash / rad etish joriy xodim (bogʻlangan Telegram) nomidan. */
@Component
class OrderTelegramActions implements TelegramOrderActions {

    private final Orders orders;
    private final CurrentActor currentActor;
    private final org.springframework.jdbc.core.simple.JdbcClient jdbc;

    OrderTelegramActions(Orders orders, CurrentActor currentActor, org.springframework.jdbc.core.simple.JdbcClient jdbc) {
        this.orders = orders;
        this.currentActor = currentActor;
        this.jdbc = jdbc;
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    private static Set<String> permissions() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth == null ? Set.of() : auth.getAuthorities().stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
    }

    @Override
    public void approve(long orderId, long submission) {
        orders.approveFromTelegram(actor(), orderId, submission, permissions());
    }

    @Override
    public void reject(long orderId, String reason, long submission) {
        orders.rejectFromTelegram(actor(), orderId, reason, submission, permissions());
    }

    @Override
    public String number(long orderId) {
        return jdbc.sql("SELECT number FROM sales_order WHERE id = :id").param("id", orderId).query(String.class).optional().orElse("");
    }
}
