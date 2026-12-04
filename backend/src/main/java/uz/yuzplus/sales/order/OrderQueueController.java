package uz.yuzplus.sales.order;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;

/**
 * NQ — buyurtma navbati: «Shoshilinch» (orders.urgent — Filial rahbari, Direktor), «Navbatsiz berish» (orders.outOfQueue — Ombor
 * mudiri), toʻxtatish sababi (orders.hold), filial kutish chegaralari (orders.queueSla) va «Turib qolgan buyurtmalar» hisoboti.
 */
@RestController
@Tag(name = "orders", description = "Buyurtmalar")
class OrderQueueController {

    record UrgentRequest(@NotNull(message = "{validation.required}") Boolean urgent,
            @NotBlank(message = "{validation.required}") @Size(max = 300) String reason) {}

    record AssignPickerRequest(@NotNull(message = "{validation.required}") Long pickerId,
            @NotBlank(message = "{validation.required}") @Size(max = 300) String reason) {}

    record HoldRequest(@NotNull(message = "{validation.required}") OrderQueue.HoldReason reason, @Schema(nullable = true) @Size(max = 300) String note) {}

    record SlaRequest(@NotNull(message = "{validation.required}") @Min(1) @Max(719) Integer warnHours,
            @NotNull(message = "{validation.required}") @Min(2) @Max(720) Integer alertHours) {}

    @Schema(description = "Navbatsiz berish uchun yigʻuvchi")
    record PickerOption(long id, String name, @Schema(nullable = true, description = "Hozir yigʻayotgan buyurtma raqami") String busyWith,
            @Schema(description = "Unga navbatsiz berilgan, hali boshlanmagan buyurtmalar") int assigned) {}

    private final OrderQueue queue;
    private final CurrentActor currentActor;
    private final JdbcClient jdbc;

    OrderQueueController(OrderQueue queue, CurrentActor currentActor, JdbcClient jdbc) {
        this.queue = queue;
        this.currentActor = currentActor;
        this.jdbc = jdbc;
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    private static boolean has(Authentication auth, String key) {
        return auth.getAuthorities().stream().anyMatch(a -> key.equals(a.getAuthority()));
    }

    @PostMapping("/api/orders/{id}/urgent")
    @PreAuthorize("hasAuthority('orders.urgent')")
    @Operation(summary = "Shoshilinch belgisi (NQ)", description = "Tasdiqda yoki Navbatda: navbat boshiga oʻtadi; sabab majburiy, audit.")
    void orderUrgent(@PathVariable long id, @Valid @RequestBody UrgentRequest r) {
        queue.urgent(actor(), id, r.urgent(), r.reason());
    }

    @PostMapping("/api/orders/{id}/assign-picker")
    @PreAuthorize("hasAuthority('orders.outOfQueue')")
    @Operation(summary = "Navbatsiz berish (NQ)", description = "Navbatdagi (vaqt berilgan, toʻxtatilmagan) buyurtma tanlangan yigʻuvchiga — uning "
            + "«Keyingisi»da birinchi chiqadi; sabab majburiy, audit, yigʻuvchiga bildirishnoma.")
    void assignPicker(@PathVariable long id, @Valid @RequestBody AssignPickerRequest r) {
        queue.assignPicker(actor(), id, r.pickerId(), r.reason());
    }

    @DeleteMapping("/api/orders/{id}/assign-picker")
    @PreAuthorize("hasAuthority('orders.outOfQueue')")
    @Operation(summary = "Navbatsiz berishni bekor qilish (NQ)", description = "Buyurtma umumiy navbatga qaytadi.")
    void unassignPicker(@PathVariable long id) {
        queue.unassignPicker(actor(), id);
    }

    @GetMapping("/api/orders/pickers")
    @PreAuthorize("hasAuthority('orders.outOfQueue')")
    @Operation(summary = "Yigʻuvchilar (NQ)", description = "Filialdagi faol yigʻuvchilar: hozir nima yigʻayapti va unga berilganlar soni.")
    List<PickerOption> queuePickers(@Parameter(description = "Filial") @RequestParam long branchId) {
        if (!actor().canAccessBranch(branchId)) {
            return List.of();
        }
        return jdbc.sql("""
                SELECT e.id, e.full_name AS name,
                       (SELECT o.number FROM sales_order o WHERE o.picker_id = e.id AND o.status = 'PICKING' ORDER BY o.id LIMIT 1) AS busy_with,
                       (SELECT count(*) FROM sales_order o WHERE o.assigned_picker_id = e.id AND o.status = 'QUEUED') AS assigned
                FROM employee e JOIN role_permission rp ON rp.role_id = e.role_id AND rp.permission_key = 'picking.do'
                WHERE e.status = 'ACTIVE' AND e.branch_id = :b
                ORDER BY e.full_name, e.id""")
                .param("b", branchId)
                .query((rs, n) -> new PickerOption(rs.getLong("id"), rs.getString("name"), rs.getString("busy_with"), rs.getInt("assigned")))
                .list();
    }

    @PostMapping("/api/orders/{id}/hold")
    @PreAuthorize("hasAnyAuthority('orders.hold', 'orders.manage')")
    @Operation(summary = "Toʻxtatish (NQ)", description = "Tasdiqda yoki Navbatda. Sabab: NO_STOCK — Ombor mudiri / Yigʻuvchi, CUSTOMER_ASKED — Operator "
            + "(buyurtma yaratuvchi), OTHER — izoh majburiy. Navbatdagi joy saqlanadi, yigʻuvchiga berilmaydi.")
    void holdOrder(@PathVariable long id, @Valid @RequestBody HoldRequest r, Authentication auth) {
        boolean warehouse = has(auth, "picking.do") || has(auth, "orders.check") || has(auth, "orders.queue");
        boolean sales = has(auth, "orders.create");
        queue.hold(actor(), id, r.reason(), r.note(), warehouse, sales, has(auth, "orders.manage"));
    }

    @PostMapping("/api/orders/{id}/release")
    @PreAuthorize("hasAnyAuthority('orders.hold', 'orders.manage')")
    @Operation(summary = "Davom ettirish (NQ)", description = "Toʻxtatish olib tashlanadi — buyurtma navbatdagi joyiga qaytadi.")
    void releaseOrder(@PathVariable long id) {
        queue.release(actor(), id);
    }

    @GetMapping("/api/orders/queue/sla")
    @PreAuthorize("hasAuthority('orders.queueSla')")
    @Operation(summary = "Kutish chegaralari (NQ)", description = "Filiallar boʻyicha sariq/qizil chegaralar, soat (standart 24 / 48).")
    List<OrderQueue.BranchSla> queueSlas() {
        return queue.branchSlas(actor());
    }

    @PutMapping("/api/orders/queue/sla/{branchId}")
    @PreAuthorize("hasAuthority('orders.queueSla')")
    @Operation(summary = "Kutish chegaralarini saqlash (NQ)", description = "1 ≤ sariq < qizil ≤ 720 soat; audit.")
    OrderQueue.BranchSla saveQueueSla(@PathVariable long branchId, @Valid @RequestBody SlaRequest r) {
        return queue.saveSla(actor(), branchId, r.warnHours(), r.alertHours());
    }

    @GetMapping("/api/reports/stuck-orders")
    @PreAuthorize("hasAnyAuthority('reports.all', 'reports.view')")
    @Operation(summary = "Turib qolgan buyurtmalar (NQ)", description = "Sariq chegaradan uzoq kutayotgan, yoʻlga chiqmagan buyurtmalar: sabab × soni × "
            + "oʻrtacha kun va roʻyxat (eng uzoq kutgani birinchi).")
    OrderQueue.StuckReport stuckOrders(@Parameter(description = "F1: faqat shu filial") @RequestParam(required = false) Long branchId) {
        return queue.stuck(actor().scopedTo(branchId));
    }
}
