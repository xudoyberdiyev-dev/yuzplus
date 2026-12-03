package uz.yuzplus.sales.order;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.text.Texts;

/**
 * V1T-4: ommaviy «Hisobdan oʻtkazish». Har buyurtma mavjud {@link OrderPicking#check} orqali ALOHIDA tranzaksiyada (barcha qatorlar
 * «Tekshirildi», joylar soni — har biriga alohida); biri yiqilsa qolganlari oʻtadi. Bir martada ≤ {@value #MAX}.
 */
@Service
class OrderBulkCheck {

    static final int MAX = 50;
    private static final Logger log = LoggerFactory.getLogger(OrderBulkCheck.class);

    record BulkCheckItem(@NotNull(message = "{validation.required}") Long id,
            @NotNull(message = "{validation.required}") @Min(1) @Max(10_000) Integer places) {}

    record BulkCheckRequest(@NotNull(message = "{validation.required}") @Size(min = 1, max = MAX) List<@Valid BulkCheckItem> items) {}

    record BulkCheckResult(long id, @Schema(nullable = true) String number, boolean ok,
            @Schema(nullable = true, description = "Oʻtmagan boʻlsa — i18n kalit") String code,
            @Schema(nullable = true, description = "Oʻtmagan boʻlsa — sabab (foydalanuvchi tilida)") String message) {}

    private final OrderPicking picking;
    private final JdbcClient jdbc;
    private final MessageSource messages;

    OrderBulkCheck(OrderPicking picking, JdbcClient jdbc, MessageSource messages) {
        this.picking = picking;
        this.jdbc = jdbc;
        this.messages = messages;
    }

    List<BulkCheckResult> check(Actor actor, List<BulkCheckItem> items) {
        if (new HashSet<>(items.stream().map(BulkCheckItem::id).toList()).size() != items.size()) {
            throw YuzplusException.badRequest("order.bulkDuplicate");
        }
        List<BulkCheckResult> out = new ArrayList<>(items.size());
        for (BulkCheckItem it : items) {
            String number = jdbc.sql("SELECT number FROM sales_order WHERE id = :id").param("id", it.id()).query(String.class).optional().orElse(null);
            try {
                List<Long> lines = jdbc.sql("SELECT id FROM sales_order_line WHERE order_id = :id").param("id", it.id()).query(Long.class).list();
                picking.check(actor, it.id(), lines, it.places());
                out.add(new BulkCheckResult(it.id(), number, true, null, null));
            } catch (YuzplusException e) {
                out.add(fail(it.id(), number, e.code(), e.args()));
            } catch (RuntimeException e) {
                log.warn("Ommaviy hisobdan oʻtkazish: buyurtma {} oʻtmadi", it.id(), e);
                out.add(fail(it.id(), number, "error.unexpected"));
            }
        }
        return out;
    }

    private BulkCheckResult fail(long id, String number, String code, Object... args) {
        return new BulkCheckResult(id, number, false, code, messages.getMessage(code, args, code, Texts.requestLocale()));
    }
}
