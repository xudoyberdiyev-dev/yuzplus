package uz.yuzplus.sales.order;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import uz.yuzplus.inventory.BatchKeys;
import uz.yuzplus.sales.order.MarkingModels.MarkBatch;
import uz.yuzplus.sales.order.MarkingModels.MarkCode;
import uz.yuzplus.sales.order.MarkingModels.MarkCodePage;
import uz.yuzplus.sales.order.MarkingModels.MarkKind;
import uz.yuzplus.sales.order.MarkingModels.MarkLine;
import uz.yuzplus.sales.order.MarkingModels.MarkMode;
import uz.yuzplus.sales.order.MarkingModels.MarkerOption;
import uz.yuzplus.sales.order.MarkingModels.MarkQueueItem;
import uz.yuzplus.sales.order.MarkingModels.MarkStatus;
import uz.yuzplus.sales.order.MarkingModels.MarkWork;
import uz.yuzplus.sales.order.MarkingModels.ScanResult;
import uz.yuzplus.sales.order.OrderModels.OrderStatus;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.db.Rows;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.gs1.Gs1Code;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.BranchStaff;

/**
 * Markirovka (SPEC 5.2 №5, 5.4, 6). HAR bir buyurtma shu bosqichdan o'tadi (egasi qarori 07.11.2026, E1).
 * «Markirovkada» buyurtmani markirovkachi boshlaydi (bitta faol ish), markirovkali qatorlarning har birligini skanerlaydi,
 * markirovkasiz qatorlarni «Tasdiqlash» bilan o'tkazadi, so'ng yakunlaydi → «Hisobdan o'tkazilmoqda». Har skanerlashda tekshiruv tartibi:
 * format → takror (global) → mahsulot (GTIN) → partiya (yig'ilgan) → tur (quti/dona) → qator to'lganmi.
 *
 * <p>V1: milliy markirovka reestri bilan integratsiya yo'q (V3) — «reestrda bor va sotilmagan» o'rniga 100+ ichidagi
 * global takror tekshiruvi (faol yoki sotilgan kod qayta qabul qilinmaydi). Tur: mahsulot birligi «dona» — D, boshqasi — Q.
 */
@Service
class OrderMarking {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    private final JdbcClient jdbc;
    private final AuditLog audit;

    private final OrderQueue orderQueue;
    private final uz.yuzplus.shared.settings.SystemSettings settings;
    private final uz.yuzplus.notification.Notifications notifications;

    /** INT-1: Asl Belgisi «qatʼiy rejimi» (integration moduli beradi; boʻlmasa — tekshiruv yoʻq). */
    private final org.springframework.beans.factory.ObjectProvider<uz.yuzplus.sales.MarkingCodeGate> codeGates;

    private final uz.yuzplus.shared.security.ClientZoneScope zoneScope;

    /** MK1: kirimdagi kodlar reyestri (ogohlantirish rejimi — hech narsani toʻxtatmaydi). */
    private final uz.yuzplus.inventory.MarkingCodes markingCodes;

    OrderMarking(JdbcClient jdbc, AuditLog audit, OrderQueue orderQueue, uz.yuzplus.shared.settings.SystemSettings settings,
            uz.yuzplus.notification.Notifications notifications,
            org.springframework.beans.factory.ObjectProvider<uz.yuzplus.sales.MarkingCodeGate> codeGates, uz.yuzplus.shared.security.ClientZoneScope zoneScope,
            uz.yuzplus.inventory.MarkingCodes markingCodes) {
        this.markingCodes = markingCodes;
        this.codeGates = codeGates;
        this.zoneScope = zoneScope;
        this.orderQueue = orderQueue;
        this.settings = settings;
        this.notifications = notifications;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    private record Head(long id, String number, long branchId, OrderStatus status, Long markerId) {}

    private Head lock(long id, Actor actor) {
        return jdbc.sql("SELECT id, number, branch_id, status, marker_id FROM sales_order WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query((rs, n) -> new Head(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"),
                        OrderStatus.valueOf(rs.getString("status")), (Long) rs.getObject("marker_id")))
                .optional()
                .filter(h -> actor.canAccessBranch(h.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    /** Bekor qilish yoki «Yig'ishga qaytarish»da: buyurtmaning faol kodlari bo'shaydi (tarixda qoladi). */
    static void releaseCodes(JdbcClient jdbc, uz.yuzplus.inventory.MarkingCodes registry, long orderId, long by, String reason) {
        releaseCodes(jdbc, registry, orderId, null, by, reason);
    }

    /**
     * Faqat tanlangan qatorlar kodlari (null — butun buyurtma) bekor qilinadi. MK1: reyestrda shu buyurtmaga chiqqan dona kodlari
     * omborga qaytadi.
     */
    static void releaseCodes(JdbcClient jdbc, uz.yuzplus.inventory.MarkingCodes registry, long orderId, java.util.Collection<Long> lines,
            long by, String reason) {
        if (lines != null && lines.isEmpty()) {
            return;
        }
        List<List<String>> units = jdbc.sql("""
                SELECT gtin, serial FROM sales_order_mark WHERE order_id = :o AND status = 'ACTIVE' AND kind <> 'A'
                  AND gtin IS NOT NULL AND serial IS NOT NULL""" + (lines == null ? "" : " AND line_id IN (:lines)") + " ORDER BY id")
                .param("o", orderId)
                .params(lines == null ? Map.of() : Map.of("lines", lines))
                .query((rs, i) -> List.of(rs.getString("gtin"), rs.getString("serial")))
                .list();
        if (!units.isEmpty()) {
            String number = jdbc.sql("SELECT number FROM sales_order WHERE id = :o").param("o", orderId).query(String.class).single();
            // Qulf — marking_code.id tartibida (kirimni bekor qilish bilan bir xil), deadlock yoʻq
            registry.unshippedAll(units, orderId, number, by);
        }
        jdbc.sql("""
                UPDATE sales_order_mark SET status = 'RELEASED', closed_by = :by, closed_at = now(), close_reason = :r
                WHERE order_id = :o AND status = 'ACTIVE'""" + (lines == null ? "" : " AND line_id IN (:lines)"))
                .param("by", by)
                .param("r", reason)
                .param("o", orderId)
                .params(lines == null ? Map.of() : Map.of("lines", lines))
                .update();
        // Markirovkasiz qatorlar tasdig'i ham yopiladi (E1) — qayta yig'ishdan keyin yana tasdiqlanadi
        jdbc.sql("UPDATE sales_order_mark_confirm SET active = false, closed_at = now() WHERE order_id = :o AND active"
                        + (lines == null ? "" : " AND line_id IN (:lines)"))
                .param("o", orderId)
                .params(lines == null ? Map.of() : Map.of("lines", lines))
                .update();
    }

    /** Markirovkachi navbati: «Markirovkada» buyurtmalar (o'z filiali), boshlanganlari oldin. */
    @Transactional(readOnly = true)
    List<MarkQueueItem> queue(Actor actor) {
        List<MarkQueueItem> items = jdbc.sql("""
                SELECT o.id, o.number, c.name AS customer, o.branch_id, o.mark_minutes, mk.full_name AS marker, o.marker_id, o.mark_started_at,
                       o.assigned_marker_id, am.full_name AS assigned_marker,
                       o.status_changed_at, o.delivery_type, o.delivery_date, o.note, pk.full_name AS picker,
                       (SELECT s.invoice_number FROM sale s WHERE s.order_id = o.id ORDER BY s.id DESC LIMIT 1) AS invoice,
                       (SELECT coalesce(sum(l.qty) FILTER (WHERE lower(u.short_name) <> 'dona'), 0) FROM sales_order_line l
                        JOIN product p ON p.id = l.product_id JOIN unit u ON u.id = p.unit_id
                        WHERE l.order_id = o.id AND p.marked AND (o.repick_line_ids IS NULL OR l.id = ANY (o.repick_line_ids))) AS boxes,
                       (SELECT coalesce(sum(l.qty) FILTER (WHERE lower(u.short_name) = 'dona'), 0) FROM sales_order_line l
                        JOIN product p ON p.id = l.product_id JOIN unit u ON u.id = p.unit_id
                        WHERE l.order_id = o.id AND p.marked AND (o.repick_line_ids IS NULL OR l.id = ANY (o.repick_line_ids))) AS units,
                       (SELECT count(*) FROM sales_order_line l JOIN product p ON p.id = l.product_id
                        WHERE l.order_id = o.id AND p.marked AND (o.repick_line_ids IS NULL OR l.id = ANY (o.repick_line_ids))) AS lines,
                       (SELECT count(*) FROM sales_order_line l JOIN product p ON p.id = l.product_id
                        WHERE l.order_id = o.id AND NOT p.marked AND (o.repick_line_ids IS NULL OR l.id = ANY (o.repick_line_ids))) AS unmarked,
                       (SELECT coalesce(sum(l.qty), 0) FROM sales_order_line l JOIN product p ON p.id = l.product_id
                        WHERE l.order_id = o.id AND p.marked AND (o.repick_line_ids IS NULL OR l.id = ANY (o.repick_line_ids))) AS total_qty
                FROM sales_order o JOIN counterparty c ON c.id = o.customer_id LEFT JOIN employee mk ON mk.id = o.marker_id
                LEFT JOIN employee pk ON pk.id = o.picker_id LEFT JOIN employee am ON am.id = o.assigned_marker_id
                WHERE o.status = 'MARKING'
                ORDER BY o.mark_started_at NULLS LAST, (o.assigned_marker_id IS NOT NULL) DESC, o.urgent DESC, o.status_changed_at, o.id""")
                .query((rs, n) -> {
                    if (!actor.canAccessBranch(rs.getLong("branch_id"))) {
                        return null;
                    }
                    Instant started = instant(rs.getTimestamp("mark_started_at"));
                    Integer minutes = Rows.intOrNull(rs, "mark_minutes");
                    return new MarkQueueItem(rs.getLong("id"), rs.getString("number"), rs.getString("customer"), rs.getInt("lines"),
                            rs.getLong("total_qty"), rs.getInt("unmarked"), minutes, rs.getString("marker"), (Long) rs.getObject("marker_id"), started,
                            deadline(started, minutes), rs.getTimestamp("status_changed_at").toInstant(), rs.getLong("boxes"), rs.getLong("units"),
                            rs.getString("picker"), rs.getString("invoice"), OrderModels.DeliveryType.valueOf(rs.getString("delivery_type")),
                            rs.getObject("delivery_date", LocalDate.class), rs.getString("note"), null, (Long) rs.getObject("assigned_marker_id"),
                            rs.getString("assigned_marker"));
                })
                .list()
                .stream()
                .filter(Objects::nonNull)
                .toList();
        // NQ: «Kutmoqda» — markirovkachi panelida ham
        Map<Long, OrderQueue.QueueInfo> infos = orderQueue.infos(items.stream().map(MarkQueueItem::id).toList());
        return items.stream().map(i -> i.withQueue(infos.get(i.id()))).toList();
    }

    /** Markirovkachining faol ishi (bo'lsa). */
    @Transactional(readOnly = true)
    Optional<MarkWork> mine(Actor actor) {
        return jdbc.sql("SELECT id FROM sales_order WHERE marker_id = :m AND status = 'MARKING'")
                .param("m", actor.employeeId())
                .query(Long.class)
                .optional()
                .map(id -> work(id, actor));
    }

    @Transactional(readOnly = true)
    MarkWork get(Actor actor, long id) {
        return work(id, actor);
    }

    // ---------- Q12-1: qatʼiy navbat ----------

    /** Sozlama: markirovkachida qatʼiy navbat (standart — yoqilgan). */
    boolean strict() {
        return settings.value(uz.yuzplus.shared.settings.SettingKey.markerStrictQueue).signum() > 0;
    }

    private static final String HEAD_WHERE = """
            WHERE o.status = 'MARKING' AND o.marker_id IS NULL
              AND (o.assigned_marker_id IS NULL OR o.assigned_marker_id = :me)
              AND (CAST(:b AS BIGINT) IS NULL OR o.branch_id = :b)""";

    /**
     * Markirovkachi uchun navbat boshi: avval unga navbatsiz berilgani, keyin shoshilinch, keyin eng eski («Markirovkada»ga oʻtgan
     * vaqti); boshqa markirovkachiga berilgani oʻtkaziladi. {@code lock} — parallel «Keyingisi»da ikki markirovkachi bir buyurtmani
     * olmasin ({@code FOR UPDATE SKIP LOCKED}).
     */
    Optional<Long> head(Actor actor, boolean lock) {
        if (!actor.allBranches() && actor.branchId() == null) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT o.id FROM sales_order o " + HEAD_WHERE
                        + " ORDER BY (o.assigned_marker_id IS NOT NULL) DESC, o.urgent DESC, o.status_changed_at, o.id LIMIT 1"
                        + (lock ? " FOR UPDATE OF o SKIP LOCKED" : ""))
                .param("me", actor.employeeId())
                .param("b", actor.allBranches() ? null : actor.branchId())
                .query(Long.class)
                .optional();
    }

    @Transactional(readOnly = true)
    MarkMode mode(Actor actor) {
        if (!actor.allBranches() && actor.branchId() == null) {
            return new MarkMode(strict(), 0, 0, 0);
        }
        return jdbc.sql("""
                SELECT count(*) AS w, count(*) FILTER (WHERE o.urgent) AS u, count(*) FILTER (WHERE o.assigned_marker_id = :me) AS a
                FROM sales_order o\s""" + HEAD_WHERE)
                .param("me", actor.employeeId())
                .param("b", actor.allBranches() ? null : actor.branchId())
                .query((rs, n) -> new MarkMode(strict(), rs.getInt("w"), rs.getInt("u"), rs.getInt("a")))
                .single();
    }

    /** «Keyingisini olish»: navbat boshini qulflab oladi va markirovkani boshlaydi. Faol ish bor — 409; navbat boʻsh — 409. */
    @Transactional
    MarkWork next(Actor actor) {
        String busy = jdbc.sql("SELECT number FROM sales_order WHERE marker_id = :m AND status = 'MARKING' LIMIT 1")
                .param("m", actor.employeeId())
                .query(String.class)
                .optional()
                .orElse(null);
        if (busy != null) {
            throw YuzplusException.conflict("marking.markerBusy", busy);
        }
        long id = head(actor, true).orElseThrow(() -> YuzplusException.conflict("marking.queueEmpty"));
        MarkWork w = doStart(actor, id);
        audit.record(AuditEntry.of("order.markNext", "sales_order", id));
        return w;
    }

    private Long assignedMarker(long id) {
        return jdbc.sql("SELECT assigned_marker_id FROM sales_order WHERE id = :id").param("id", id)
                .query((rs, n) -> Optional.ofNullable((Long) rs.getObject(1))).single().orElse(null);
    }

    /** Qatʼiy navbatda markirovkachi oʻzi tanlab boshlashi mumkinmi: faqat unga berilgani yoki navbat boshi. */
    private void checkMayStart(Actor actor, long id) {
        Long assigned = assignedMarker(id);
        if (assigned != null) {
            if (assigned != actor.employeeId()) {
                throw YuzplusException.conflict("queue.assignedOtherMarker");
            }
            return;
        }
        if (head(actor, false).filter(h -> h == id).isEmpty()) {
            throw YuzplusException.conflict("queue.notNext");
        }
    }

    /** Navbatsiz berish (Ombor mudiri, orders.outOfQueue): boshlanmagan «Markirovkada» buyurtma tanlangan markirovkachiga; sabab majburiy. */
    @Transactional
    void assignMarker(Actor actor, long id, long markerId, String why) {
        Head h = lock(id, actor);
        if (h.status() != OrderStatus.MARKING) {
            throw YuzplusException.conflict("order.badStatus", h.status().name());
        }
        if (h.markerId() != null) {
            throw YuzplusException.conflict("marking.taken");
        }
        String r = why == null ? "" : why.strip();
        if (r.isEmpty()) {
            throw YuzplusException.badRequest("queue.reasonRequired");
        }
        boolean marker = jdbc.sql(BranchStaff.sql("""
                SELECT EXISTS (SELECT 1 FROM employee e JOIN role_permission rp ON rp.role_id = e.role_id AND rp.permission_key = 'marking.scan'
                               JOIN role r ON r.id = e.role_id
                               WHERE e.id = :p AND e.status = 'ACTIVE' AND (e.branch_id = :b OR {ALL_BRANCHES}))"""))
                .param("p", markerId)
                .param("b", h.branchId())
                .query(Boolean.class)
                .single();
        if (!marker) {
            throw YuzplusException.badRequest("queue.notMarker");
        }
        Long before = assignedMarker(id);
        jdbc.sql("""
                UPDATE sales_order SET assigned_marker_id = :p, assigned_marker_by = :by, assigned_marker_at = now(), assigned_marker_reason = :r,
                       updated_at = now(), version = version + 1 WHERE id = :id""")
                .param("p", markerId).param("by", actor.employeeId()).param("r", r).param("id", id).update();
        audit.record(AuditEntry.of("order.outOfQueueMarker", "sales_order", id)
                .change(before == null ? null : Map.of("marker", before), Map.of("marker", markerId))
                .withReason(r));
        notifications.notifyEmployees(List.of(markerId), notifications.message("ORDER_ASSIGNED", "queue.assignedMarker", "/marking",
                "order-assigned-marker-" + id + "-" + markerId + "-" + System.currentTimeMillis(), h.number()));
    }

    @Transactional
    void unassignMarker(Actor actor, long id) {
        Head h = lock(id, actor);
        Long before = assignedMarker(id);
        if (before == null) {
            return;
        }
        if (h.status() != OrderStatus.MARKING || h.markerId() != null) {
            throw YuzplusException.conflict("order.badStatus", h.status().name());
        }
        jdbc.sql("""
                UPDATE sales_order SET assigned_marker_id = NULL, assigned_marker_by = NULL, assigned_marker_at = NULL, assigned_marker_reason = NULL,
                       updated_at = now(), version = version + 1 WHERE id = :id""").param("id", id).update();
        audit.record(AuditEntry.of("order.outOfQueueMarkerOff", "sales_order", id).change(Map.of("marker", before), null));
    }

    /** Navbatsiz berish oynasi: filialdagi faol markirovkachilar, hozirgi ishi va unga berilganlar soni. */
    @Transactional(readOnly = true)
    List<MarkerOption> markers(Actor actor, long branchId) {
        if (!actor.canAccessBranch(branchId)) {
            return List.of();
        }
        return jdbc.sql(BranchStaff.sql("""
                SELECT e.id, e.full_name,
                       (SELECT o.number FROM sales_order o WHERE o.marker_id = e.id AND o.status = 'MARKING' LIMIT 1) AS busy,
                       (SELECT count(*) FROM sales_order o WHERE o.assigned_marker_id = e.id AND o.status = 'MARKING' AND o.marker_id IS NULL) AS assigned
                FROM employee e JOIN role_permission rp ON rp.role_id = e.role_id AND rp.permission_key = 'marking.scan'
                JOIN role r ON r.id = e.role_id
                WHERE e.status = 'ACTIVE' AND (e.branch_id = :b OR {ALL_BRANCHES}) ORDER BY e.full_name"""))
                .param("b", branchId)
                .query((rs, n) -> new MarkerOption(rs.getLong("id"), rs.getString("full_name"), rs.getString("busy"), rs.getInt("assigned")))
                .list();
    }

    /** «Markirovkani boshlash»: bitta faol ish (SPEC 5.2). Q12-1: qatʼiy navbat yoqilgan boʻlsa — faqat navbat boshi yoki unga berilgani. */
    @Transactional
    MarkWork start(Actor actor, long id) {
        return doStart(actor, id, true);
    }

    private MarkWork doStart(Actor actor, long id) {
        return doStart(actor, id, false);
    }

    private MarkWork doStart(Actor actor, long id, boolean checkQueue) {
        Head h = lock(id, actor);
        if (h.status() != OrderStatus.MARKING) {
            throw YuzplusException.conflict("order.badStatus", h.status().name());
        }
        if (h.markerId() != null) {
            if (h.markerId() == actor.employeeId()) {
                return work(id, actor);
            }
            throw YuzplusException.conflict("marking.taken");
        }
        String busy = jdbc.sql("SELECT number FROM sales_order WHERE marker_id = :m AND status = 'MARKING' LIMIT 1")
                .param("m", actor.employeeId())
                .query(String.class)
                .optional()
                .orElse(null);
        if (busy != null) {
            throw YuzplusException.conflict("marking.markerBusy", busy);
        }
        if (checkQueue && strict()) {
            checkMayStart(actor, id);
        }
        jdbc.sql("UPDATE sales_order SET marker_id = :m, mark_started_at = now(), updated_at = now(), version = version + 1 WHERE id = :id")
                .param("m", actor.employeeId())
                .param("id", id)
                .update();
        audit.record(AuditEntry.of("order.markStart", "sales_order", id));
        return work(id, actor);
    }

    private Head mineLocked(Actor actor, long id) {
        Head h = lock(id, actor);
        if (h.status() != OrderStatus.MARKING) {
            throw YuzplusException.conflict("order.badStatus", h.status().name());
        }
        if (h.markerId() == null) {
            throw YuzplusException.conflict("marking.notStarted");
        }
        if (h.markerId() != actor.employeeId()) {
            throw YuzplusException.forbidden("marking.notMarker");
        }
        return h;
    }

    private record Target(long lineId, long productId, int lineQty, String gtin, String productName, Integer boxSize) {}

    private record PickedBatch(long batchId, String number, LocalDate expiry, int qty) {}

    /** Bitta kodni skanerlash: tekshiruv tartibi SPEC 6 bo'yicha; birinchi xato qaytariladi (katta qizil ekran). */
    @Transactional
    ScanResult scan(Actor actor, long id, String raw, Long lineId, String gtin) {
        Head h = mineLocked(actor, id);
        boolean strict = lockStrict(h);
        long markId = accept(actor, h, id, raw, lineId, gtin);
        uz.yuzplus.inventory.MarkingCodes.ScanOutcome reg = registry(actor, h, markId, strict);
        MarkWork w = work(id, actor);
        MarkCode accepted = w.codes().stream().filter(c -> c.id() == markId).findFirst().orElseThrow();
        return new ScanResult(accepted, w, warning(reg));
    }

    /**
     * MK2: qatʼiy rejim yoqilgan boʻlsa — buyurtma mahsulotlari boʻyicha «kodsiz qoldiq» qulfi (reyestr qatorlaridan oldin).
     * Qaytaradi: qatʼiy rejimmi.
     */
    private boolean lockStrict(Head h) {
        if (!markingCodes.strict()) {
            return false;
        }
        markingCodes.lockUncoded(h.branchId(), jdbc.sql("SELECT DISTINCT product_id FROM sales_order_line WHERE order_id = :o")
                .param("o", h.id()).query(Long.class).list());
        return true;
    }

    /** MK1 ogohlantirish kaliti: reyestrda yoʻq — {@code marking.notInRegistry}; boshqa filial / holat — {@code marking.registryMismatch}. */
    static String warning(uz.yuzplus.inventory.MarkingCodes.ScanOutcome reg) {
        return switch (reg) {
            case NOT_IN_REGISTRY -> "marking.notInRegistry";
            case MISMATCH -> "marking.registryMismatch";
            case SHIPPED, UNTRACKED -> null;
        };
    }

    /**
     * MK1: qabul qilingan dona kodi reyestrda boʻlsa — «Mijozga chiqdi»; boʻlmasa — faqat ogohlantirish natijasi. Quti (SSCC) kodlari
     * reyestrda yoʻq (MK3) — tekshirilmaydi.
     */
    private uz.yuzplus.inventory.MarkingCodes.ScanOutcome registry(Actor actor, Head h, long markId, boolean strict) {
        record M(String gtin, String serial, String kind, long productId) {}
        M m = jdbc.sql("""
                SELECT m.gtin, m.serial, m.kind, l.product_id FROM sales_order_mark m JOIN sales_order_line l ON l.id = m.line_id WHERE m.id = :m""")
                .param("m", markId)
                .query((rs, n) -> new M(rs.getString("gtin"), rs.getString("serial"), rs.getString("kind"), rs.getLong("product_id")))
                .single();
        if ("A".equals(m.kind())) {
            if (strict) {
                // MK2 qatʼiy rejim: quti ichidagi donalar MK3 gacha reyestrda tekshirilmaydi — quti kodi qabul qilinmaydi
                throw YuzplusException.conflict("marking.strict.box");
            }
            return uz.yuzplus.inventory.MarkingCodes.ScanOutcome.UNTRACKED;
        }
        uz.yuzplus.inventory.MarkingCodes.ScanOutcome out =
                markingCodes.shippedToCustomer(h.branchId(), m.productId(), m.gtin(), m.serial(), h.id(), h.number(), actor.employeeId());
        if (strict) {
            // MK2 qatʼiy rejim: reyestrda yoʻq kod — faqat «kodsiz qoldiq» qolgan boʻlsa (joriy dona ham hisobda). Mahsulot kodlari
            // umuman kiritilmagan boʻlsa (UNTRACKED) — butun qoldiq kodsiz, oʻtadi. Boshqa filial / holatdagi kod (MISMATCH) — rad
            // (qatʼiy rejim oʻchiq boʻlsa — MK1 dagidek faqat ogohlantirish).
            if (out == uz.yuzplus.inventory.MarkingCodes.ScanOutcome.MISMATCH) {
                throw YuzplusException.conflict("marking.strict.mismatch");
            }
            if (out == uz.yuzplus.inventory.MarkingCodes.ScanOutcome.NOT_IN_REGISTRY
                    && markingCodes.uncodedLeft(h.branchId(), m.productId()) < 0) {
                throw YuzplusException.conflict("marking.strict.notInRegistry");
            }
        }
        return out;
    }

    /** Bitta qatorning natijasi (Excel'dan yuklash). */
    record ImportOutcome(String code, boolean ok, String productName, String errorCode, Object[] errorArgs, String warning) {}

    /**
     * Tayyor fayldagi kodlar (egasi 13.11, O5): har biri qo'lda skanerlash bilan bir xil tekshiruvdan o'tadi, ketma-ket
     * (fayl ichidagi takror va qator to'lishi ham hisobga olinadi). {@code apply=false} — oldindan ko'rish, hech narsa
     * saqlanmaydi; {@code apply=true} — mos kelganlari qabul qilinadi, qolgani qo'lda skanerlanadi.
     */
    @Transactional
    List<ImportOutcome> importCodes(Actor actor, long id, List<MarkingImport.FileCode> raws, boolean apply) {
        Head h = mineLocked(actor, id);
        boolean strict = lockStrict(h);
        // MK1: reyestrdagi kodlar oldindan barqaror tartibda qulflanadi (fayl tartibida emas) — parallel soʻrovlar kutib qolmaydi
        List<List<String>> units = new ArrayList<>();
        for (MarkingImport.FileCode fc : raws) {
            if (Gs1Code.parse(fc.code()) instanceof Gs1Code.Ok ok && ok.code().kind() != Gs1Code.Kind.AGGREGATE) {
                units.add(java.util.Arrays.asList(ok.code().gtin(), ok.code().serial()));
            }
        }
        markingCodes.lockAll(units);
        List<ImportOutcome> out = new ArrayList<>();
        for (MarkingImport.FileCode fc : raws) {
            String raw = fc.code();
            jdbc.sql("SAVEPOINT mark_import").update();
            try {
                long markId = accept(actor, h, id, raw, null, fc.gtin());
                String warning = warning(registry(actor, h, markId, strict));
                String product = jdbc.sql("""
                        SELECT p.name FROM sales_order_mark m JOIN sales_order_line l ON l.id = m.line_id
                        JOIN product p ON p.id = l.product_id WHERE m.id = :m""")
                        .param("m", markId).query(String.class).single();
                jdbc.sql("RELEASE SAVEPOINT mark_import").update();
                out.add(new ImportOutcome(raw, true, product, null, null, warning));
            } catch (YuzplusException e) {
                jdbc.sql("ROLLBACK TO SAVEPOINT mark_import").update();
                out.add(new ImportOutcome(raw, false, null, e.code(), e.args(), null));
            }
        }
        long ok = out.stream().filter(ImportOutcome::ok).count();
        if (apply) {
            audit.record(AuditEntry.of("order.markImport", "sales_order", id)
                    .change(null, Map.of("accepted", ok, "rejected", out.size() - ok)));
        } else {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        }
        return out;
    }

    /**
     * Tekshiruv va yozish (skaner va fayl uchun umumiy). Qaytaradi: qabul qilingan kod id.
     *
     * <p>O16: dona kodi (01+21) — 1 birlik; partiya (10) bo'lsa yig'ilgan partiya bilan mos bo'lishi shart, bo'lmasa — qatorning
     * yig'ilgan partiyalaridan bo'sh joyi boriga bog'lanadi. Quti (SSCC) — mahsulotning «1 qadoqdagi dona» (yo'q bo'lsa «qadoqdagi
     * soni») birlik; qaysi qatorga — GTIN (Excel ustuni), qo'lda tanlangan qator yoki yagona mos qator.
     */
    private long accept(Actor actor, Head h, long id, String raw, Long lineIdHint, String gtinHint) {
        Gs1Code code = switch (Gs1Code.parse(raw)) {
            case Gs1Code.Ok ok -> ok.code();
            case Gs1Code.Error e -> throw YuzplusException.badRequest(e.key());
        };
        boolean aggregate = code.kind() == Gs1Code.Kind.AGGREGATE;
        // Takror — barcha buyurtmalar bo'yicha (SSCC — GTIN'dan qat'i nazar)
        Optional<String> usedIn = (aggregate
                ? jdbc.sql("""
                        SELECT o.number FROM sales_order_mark m JOIN sales_order o ON o.id = m.order_id
                        WHERE m.kind = 'A' AND m.serial = :s AND m.status IN ('ACTIVE', 'SOLD') LIMIT 1""")
                : jdbc.sql("""
                        SELECT o.number FROM sales_order_mark m JOIN sales_order o ON o.id = m.order_id
                        WHERE m.gtin = :g AND m.serial = :s AND m.kind <> 'A' AND m.status IN ('ACTIVE', 'SOLD') LIMIT 1""")
                        .param("g", code.gtin()))
                .param("s", code.serial())
                .query(String.class)
                .optional();
        if (usedIn.isPresent()) {
            throw usedIn.get().equals(h.number())
                    ? YuzplusException.conflict("marking.duplicateHere")
                    : YuzplusException.conflict("marking.duplicate", usedIn.get());
        }
        // Buyurtmaning markirovkali qatorlari (qayta yig'ishda — faqat qaytarilgan qatorlar)
        List<Target> targets = jdbc.sql("""
                SELECT l.id, l.product_id, l.qty, p.name, coalesce(p.per_pack, p.pack_qty) AS box_size,
                       array_to_string(ARRAY(SELECT b.barcode FROM product_barcode b WHERE b.product_id = p.id ORDER BY b.id), ',') AS barcodes
                FROM sales_order_line l JOIN product p ON p.id = l.product_id JOIN sales_order so ON so.id = l.order_id
                WHERE l.order_id = :o AND p.marked AND (so.repick_line_ids IS NULL OR l.id = ANY (so.repick_line_ids))
                ORDER BY l.line_no""")
                .param("o", id)
                .query((rs, n) -> {
                    // Quti uchun GTIN — mahsulotning birinchi GTIN'ga aylanadigan shtrix-kodi
                    String all = rs.getString("barcodes");
                    String gtin = null;
                    for (String bc : all == null || all.isEmpty() ? new String[0] : all.split(",")) {
                        if (gtin == null) {
                            gtin = Gs1Code.gtin14(bc).orElse(null);
                        }
                    }
                    return new Target(rs.getLong("id"), rs.getLong("product_id"), rs.getInt("qty"), gtin == null ? "" : gtin,
                            rs.getString("name"), Rows.intOrNull(rs, "box_size"));
                })
                .list();
        Target t;
        if (!aggregate) {
            t = targets.stream().filter(x -> productHasGtin(x.productId(), code.gtin())).findFirst()
                    .orElseThrow(() -> YuzplusException.conflict("marking.productMismatch"));
        } else {
            t = aggregateTarget(id, targets, lineIdHint, gtinHint);
        }
        int units = 1;
        if (aggregate) {
            if (t.boxSize() == null) {
                throw YuzplusException.conflict("marking.boxSizeUnknown", t.productName());
            }
            units = t.boxSize();
        }
        // Partiya: yig'uvchi tasdiqlagan (sof yig'ilgan) partiyalardan biri. Bonus partiya «-B» qo'shimchasisiz ham mos.
        List<PickedBatch> picked = pickedBatches(id, t.lineId());
        Map<Long, Integer> used = new LinkedHashMap<>();
        jdbc.sql("SELECT batch_id, sum(units)::int AS n FROM sales_order_mark WHERE order_id = :o AND line_id = :l AND status = 'ACTIVE' GROUP BY batch_id")
                .param("o", id).param("l", t.lineId())
                .query((rs, n) -> used.put(rs.getLong("batch_id"), rs.getInt("n")))
                .list();
        PickedBatch batch;
        if (code.batch() != null) {
            batch = picked.stream().filter(b -> sameBatch(b.number(), code.batch())).findFirst().orElse(null);
            if (batch == null) {
                throw YuzplusException.conflict("marking.batchMismatch", String.join(", ", picked.stream().map(PickedBatch::number).toList()));
            }
        } else {
            final int need = units;
            batch = picked.stream().filter(b -> b.qty() - used.getOrDefault(b.batchId(), 0) >= need).findFirst()
                    .orElseGet(() -> picked.stream().filter(b -> b.qty() > used.getOrDefault(b.batchId(), 0)).findFirst().orElse(null));
            if (batch == null) {
                throw YuzplusException.conflict("marking.lineFull");
            }
        }
        int left = batch.qty() - used.getOrDefault(batch.batchId(), 0);
        if (left <= 0) {
            throw YuzplusException.conflict("marking.lineFull");
        }
        if (units > left) {
            throw YuzplusException.conflict("marking.boxTooBig", units, left);
        }
        String gtin = aggregate ? t.gtin() : code.gtin();
        if (gtin == null || !gtin.matches("\\d{14}")) {
            throw YuzplusException.conflict("marking.productNoGtin", t.productName());
        }
        long markId;
        try {
            markId = jdbc.sql("""
                    INSERT INTO sales_order_mark (order_id, line_id, batch_id, gtin, serial, batch_no, expiry_date, kind, units, raw, scanned_raw,
                                                  scanned_by)
                    VALUES (:o, :l, :b, :g, :s, :bn, :e, :k, :u, :raw, :sraw, :by) RETURNING id""")
                    .param("o", id)
                    .param("l", t.lineId())
                    .param("b", batch.batchId())
                    .param("g", gtin)
                    .param("s", code.serial())
                    .param("bn", code.batch() != null ? code.batch() : truncate(batch.number(), 20))
                    .param("e", code.expiry() == null ? null : Date.valueOf(code.expiry()))
                    .param("k", aggregate ? "A" : "D")
                    .param("u", units)
                    .param("raw", code.humanReadable())
                    .param("sraw", Gs1Code.scanned(raw))
                    .param("by", actor.employeeId())
                    .query(Long.class)
                    .single();
        } catch (DuplicateKeyException e) {
            // Parallel skanerlash: boshqa buyurtmada shu daqiqada qabul qilindi
            throw YuzplusException.conflict("marking.duplicate", "—");
        }
        // O10a: yangi kod Saplayn'da tekshirilmagan — tekshiruv faylini qayta yuklab olish kerak
        jdbc.sql("UPDATE sales_order SET mark_exported_at = NULL WHERE id = :id AND mark_exported_at IS NOT NULL").param("id", id).update();
        return markId;
    }

    private boolean productHasGtin(long productId, String gtin) {
        return jdbc.sql("SELECT barcode FROM product_barcode WHERE product_id = :p").param("p", productId).query(String.class).list().stream()
                .anyMatch(bc -> Gs1Code.gtin14(bc).filter(gtin::equals).isPresent());
    }

    /**
     * Quti (SSCC) qaysi qatorga: (1) qo'lda tanlangan qator; (2) GTIN (Excel ustuni, EAN-13 → GTIN-14); (3) yagona markirovkali qator;
     * (4) qutisi sig'adigan yagona qator. Aks holda — «Mahsulotni tanlang» (marking.aggregateNeedProduct).
     */
    private Target aggregateTarget(long orderId, List<Target> targets, Long lineIdHint, String gtinHint) {
        if (lineIdHint != null) {
            return targets.stream().filter(x -> x.lineId() == lineIdHint).findFirst()
                    .orElseThrow(() -> YuzplusException.conflict("marking.productMismatch"));
        }
        if (gtinHint != null && !gtinHint.isBlank()) {
            String g = Gs1Code.gtin14(gtinHint.strip()).orElse(null);
            if (g == null) {
                throw YuzplusException.badRequest("marking.gtinInvalid");
            }
            List<Target> byGtin = targets.stream().filter(x -> productHasGtin(x.productId(), g)).toList();
            if (byGtin.isEmpty()) {
                throw YuzplusException.conflict("marking.productMismatch");
            }
            return firstWithRoom(orderId, byGtin);
        }
        if (targets.isEmpty()) {
            throw YuzplusException.conflict("marking.productMismatch");
        }
        if (targets.size() == 1) {
            return targets.getFirst();
        }
        List<Target> fits = targets.stream().filter(x -> x.boxSize() != null && room(orderId, x) >= x.boxSize()).toList();
        if (fits.size() == 1) {
            return fits.getFirst();
        }
        throw YuzplusException.conflict("marking.aggregateNeedProduct");
    }

    private Target firstWithRoom(long orderId, List<Target> list) {
        return list.stream().filter(x -> room(orderId, x) > 0).findFirst().orElse(list.getFirst());
    }

    private int room(long orderId, Target t) {
        int scanned = jdbc.sql("SELECT coalesce(sum(units), 0)::int FROM sales_order_mark WHERE order_id = :o AND line_id = :l AND status = 'ACTIVE'")
                .param("o", orderId).param("l", t.lineId()).query(Integer.class).single();
        return t.lineQty() - scanned;
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** Qabul qilingan kodni yakunlashdan oldin sabab bilan olib tashlash (SPEC 6). */
    @Transactional
    MarkWork remove(Actor actor, long id, long markId, String reason) {
        Head h = mineLocked(actor, id);
        int n = jdbc.sql("""
                UPDATE sales_order_mark SET status = 'REMOVED', closed_by = :by, closed_at = now(), close_reason = :r
                WHERE id = :m AND order_id = :o AND status = 'ACTIVE'""")
                .param("by", actor.employeeId())
                .param("r", reason.strip())
                .param("m", markId)
                .param("o", id)
                .update();
        if (n == 0) {
            throw YuzplusException.notFound("marking.codeUnknown");
        }
        // MK1: reyestrdagi kod omborga qaytadi (shu buyurtmaga chiqqan boʻlsa)
        jdbc.sql("SELECT gtin, serial FROM sales_order_mark WHERE id = :m AND kind <> 'A' AND gtin IS NOT NULL AND serial IS NOT NULL")
                .param("m", markId)
                .query((rs, i) -> List.of(rs.getString("gtin"), rs.getString("serial")))
                .optional()
                .ifPresent(c -> markingCodes.unshipped(c.get(0), c.get(1), id, h.number(), actor.employeeId()));
        audit.record(AuditEntry.of("order.markRemove", "sales_order", id).change(null, Map.of("mark", markId)).withReason(reason.strip()));
        return work(id, actor);
    }

    /**
     * «Tasdiqlash» (E1): markirovkasiz qatorlarni Markirovkachi tasdiqlaydi (bittalab yoki hammasi). Faqat shu buyurtmaning
     * markirovkasiz qatorlari (qayta yig'ishda — faqat qaytarilgan qatorlar); takror tasdiq — o'zgarishsiz.
     */
    @Transactional
    MarkWork confirm(Actor actor, long id, List<Long> lineIds) {
        mineLocked(actor, id);
        MarkWork w = work(id, actor);
        java.util.Set<Long> allowed = new java.util.HashSet<>();
        for (MarkingModels.UnmarkedLine l : w.unmarkedLines()) {
            allowed.add(l.lineId());
        }
        java.util.Set<Long> wanted = new java.util.LinkedHashSet<>(lineIds);
        if (!allowed.containsAll(wanted)) {
            throw YuzplusException.badRequest("marking.confirmMarkedLine");
        }
        int added = 0;
        for (long lineId : wanted) {
            added += jdbc.sql("""
                    INSERT INTO sales_order_mark_confirm (order_id, line_id, confirmed_by) VALUES (:o, :l, :by)
                    ON CONFLICT (line_id) WHERE active DO NOTHING""")
                    .param("o", id)
                    .param("l", lineId)
                    .param("by", actor.employeeId())
                    .update();
        }
        if (added > 0) {
            audit.record(AuditEntry.of("order.markConfirm", "sales_order", id).change(null, Map.of("lines", List.copyOf(wanted))));
        }
        return work(id, actor);
    }

    /**
     * «Yakunlash»: barcha markirovkali birliklar skanerlangan va markirovkasiz qatorlar tasdiqlangan bo'lishi shart
     * → «Hisobdan o'tkazilmoqda».
     */
    @Transactional
    void finish(Actor actor, long id, boolean verified) {
        Head head = mineLocked(actor, id);
        MarkWork w = work(id, actor);
        int left = w.lines().stream().mapToInt(l -> l.qty() - l.scanned()).sum();
        if (left > 0) {
            throw YuzplusException.conflict("marking.incomplete", left);
        }
        long unconfirmed = w.unmarkedLines().stream().filter(l -> !l.confirmed()).count();
        if (unconfirmed > 0) {
            throw YuzplusException.conflict("marking.unconfirmed", unconfirmed);
        }
        boolean hasCodes = !w.codes().isEmpty();
        // O10a: kodlar bo'lsa — avval tekshiruv fayli yuklab olinadi, keyin «Saplayn'da tekshirildi» tasdig'i
        if (hasCodes && w.exportedAt() == null) {
            throw YuzplusException.conflict("marking.notExported");
        }
        if (hasCodes && !verified) {
            throw YuzplusException.badRequest("marking.notVerified");
        }
        // MK2: qatʼiy rejimda rejim oʻchiq paytda qabul qilingan kodlar ham qayta tekshiriladi
        if (hasCodes && lockStrict(head)) {
            long bad = markingCodes.strictViolations(head.branchId(), id);
            if (bad > 0) {
                throw YuzplusException.conflict("marking.strict.finish", bad);
            }
        }
        if (hasCodes) {
            for (uz.yuzplus.sales.MarkingCodeGate gate : codeGates) {
                java.util.Optional<YuzplusException> block = gate.blockFinish(id, head.branchId());
                if (block.isPresent()) {
                    throw block.get();
                }
            }
        }
        jdbc.sql("""
                UPDATE sales_order SET status = 'CHECKING', mark_finished_at = now(), status_changed_at = now(), updated_at = now(),
                       mark_verified_by = :by, version = version + 1 WHERE id = :id""")
                .param("id", id)
                .param("by", hasCodes ? actor.employeeId() : null)
                .update();
        audit.record(AuditEntry.of("order.markFinish", "sales_order", id).change(Map.of("status", OrderStatus.MARKING.name()),
                Map.of("status", OrderStatus.CHECKING.name(), "codes", w.codes().size(), "saplaynVerified", hasCodes)));
    }

    /** Saplayn tekshiruvi fayli qatori (O10a). */
    record VerifyRow(String scanned, String code, String gtin, String serial, String product, String batch, LocalDate expiry, MarkKind kind,
            String orderNumber, String customer, String tin) {}

    /**
     * O10a «Excel'ga chiqarish»: buyurtmaning faol kodlari (to'liq skanerlangan ko'rinishda) — Saplayn'da tekshirish uchun.
     * Yuklab olingan payt qayd etiladi; shundan keyingina «Saplayn'da tekshirildi — yakunlash» mumkin.
     */
    @Transactional
    List<VerifyRow> verifyExport(Actor actor, long id) {
        mineLocked(actor, id);
        List<VerifyRow> rows = jdbc.sql("""
                SELECT coalesce(m.scanned_raw, m.raw) AS scanned, m.raw, m.gtin, m.serial, p.name AS product, m.batch_no,
                       coalesce(m.expiry_date, b.expiry_date) AS expiry, m.kind, o.number, c.name AS customer, c.tin
                FROM sales_order_mark m JOIN sales_order o ON o.id = m.order_id JOIN sales_order_line l ON l.id = m.line_id
                JOIN product p ON p.id = l.product_id JOIN batch b ON b.id = m.batch_id JOIN counterparty c ON c.id = o.customer_id
                WHERE m.order_id = :id AND m.status = 'ACTIVE' ORDER BY l.line_no, m.scanned_at, m.id""")
                .param("id", id)
                .query((rs, n) -> new VerifyRow(rs.getString("scanned"), rs.getString("raw"), rs.getString("gtin"), rs.getString("serial"),
                        rs.getString("product"), rs.getString("batch_no"),
                        rs.getDate("expiry") == null ? null : rs.getDate("expiry").toLocalDate(),
                        MarkKind.ofDb(rs.getString("kind")), rs.getString("number"), rs.getString("customer"),
                        rs.getString("tin")))
                .list();
        if (rows.isEmpty()) {
            throw YuzplusException.conflict("marking.nothingToExport");
        }
        jdbc.sql("UPDATE sales_order SET mark_exported_at = now() WHERE id = :id").param("id", id).update();
        audit.record(AuditEntry.of("order.markExport", "sales_order", id).change(null, Map.of("codes", rows.size())));
        return rows;
    }

    /** Kodlar jurnali: o'z filiali; mine — faqat o'zim skanerlaganlar; q — GTIN, seriya, partiya yoki buyurtma raqami. */
    @Transactional(readOnly = true)
    MarkCodePage codes(Actor actor, Long orderId, boolean mine, boolean today, String q, int page, int size) {
        StringBuilder where = new StringBuilder("WHERE true");
        Map<String, Object> params = new LinkedHashMap<>();
        if (!actor.allBranches()) {
            where.append(" AND o.branch_id = :branch");
            params.put("branch", actor.branchId());
        }
        if (orderId != null) {
            where.append(" AND m.order_id = :order");
            params.put("order", orderId);
        }
        if (mine) {
            where.append(" AND m.scanned_by = :me");
            params.put("me", actor.employeeId());
        }
        if (today) {
            where.append(" AND m.scanned_at >= :from");
            params.put("from", Timestamp.from(LocalDate.now(TASHKENT).atStartOfDay(TASHKENT).toInstant()));
        }
        if (q != null && !q.isBlank()) {
            where.append(" AND (m.gtin LIKE :q OR upper(m.serial) LIKE :q OR upper(m.batch_no) LIKE :q OR o.number LIKE :q)");
            params.put("q", "%" + q.strip().toUpperCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        String from = " FROM sales_order_mark m JOIN sales_order o ON o.id = m.order_id JOIN sales_order_line l ON l.id = m.line_id "
                + "JOIN product p ON p.id = l.product_id JOIN employee e ON e.id = m.scanned_by ";
        long total = jdbc.sql("SELECT count(*)" + from + where).params(params).query(Long.class).single();
        List<MarkCode> items = jdbc.sql(SELECT_CODE + from + where + " ORDER BY m.scanned_at DESC, m.id DESC LIMIT :lim OFFSET :off")
                .params(params)
                .param("lim", size)
                .param("off", (long) page * size)
                .query((rs, n) -> code(rs))
                .list();
        return new MarkCodePage(items, total, page, size);
    }

    /**
     * O10c: mijoz nomidagi kodlar (mijoz kartochkasi «Markirovka kodlari»): yetkazilgan, kodlar egasi «Mijoz nomiga» buyurtmalar.
     * O'z filiali (barcha filiallar doirasi — hammasi); q — GTIN, seriya, partiya yoki buyurtma raqami.
     */
    @Transactional(readOnly = true)
    MarkCodePage customerCodes(Actor actor, long customerId, String q, int page, int size) {
        StringBuilder where = new StringBuilder("WHERE o.customer_id = :c AND o.status = 'DELIVERED' AND m.status = 'SOLD' AND "
                + CodesOwners.LINE_EFFECTIVE + " = 'CUSTOMER'");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("c", customerId);
        if (!actor.allBranches()) {
            where.append(" AND o.branch_id = :branch");
            params.put("branch", actor.branchId());
        }
        // OK2: zonaga cheklangan operator — faqat koʻrinadigan buyurtmalar
        zoneScope.restrictedOperator().ifPresent(op -> {
            where.append(" AND ").append(uz.yuzplus.shared.security.ClientZoneScope.orderPredicate("o.customer_id", "o.created_by"));
            params.put(uz.yuzplus.shared.security.ClientZoneScope.PARAM, op);
        });
        if (q != null && !q.isBlank()) {
            where.append(" AND (m.gtin LIKE :q OR upper(m.serial) LIKE :q OR upper(m.batch_no) LIKE :q OR o.number LIKE :q)");
            params.put("q", "%" + q.strip().toUpperCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        String from = " FROM sales_order_mark m JOIN sales_order o ON o.id = m.order_id JOIN sales_order_line l ON l.id = m.line_id "
                + "JOIN product p ON p.id = l.product_id JOIN employee e ON e.id = m.scanned_by ";
        long total = jdbc.sql("SELECT count(*)" + from + where).params(params).query(Long.class).single();
        List<MarkCode> items = jdbc.sql(SELECT_CODE + from + where + " ORDER BY m.closed_at DESC, m.id DESC LIMIT :lim OFFSET :off")
                .params(params)
                .param("lim", size)
                .param("off", (long) page * size)
                .query((rs, n) -> code(rs))
                .list();
        return new MarkCodePage(items, total, page, size);
    }

    // ===== Ichki =====

    private static final String SELECT_CODE = """
            SELECT m.id, m.order_id, o.number AS order_number, m.line_id, p.name AS product, m.raw, m.gtin, m.serial, m.batch_no, m.kind,
                   m.units, m.status, e.full_name AS scanned_by, m.scanned_at, m.close_reason""";

    private static MarkCode code(ResultSet rs) throws SQLException {
        return new MarkCode(rs.getLong("id"), rs.getLong("order_id"), rs.getString("order_number"), rs.getLong("line_id"), rs.getString("product"),
                rs.getString("raw"), rs.getString("gtin"), rs.getString("serial"), rs.getString("batch_no"),
                MarkKind.ofDb(rs.getString("kind")), rs.getInt("units"), MarkStatus.valueOf(rs.getString("status")),
                rs.getString("scanned_by"), rs.getTimestamp("scanned_at").toInstant(), rs.getString("close_reason"));
    }

    private List<PickedBatch> pickedBatches(long orderId, long lineId) {
        return jdbc.sql("""
                SELECT b.id, b.number, b.expiry_date, sum(t.qty)::int AS qty FROM (
                    SELECT batch_id, qty FROM sales_order_pick WHERE order_id = :o AND line_id = :l
                    UNION ALL
                    SELECT r.batch_id, -r.qty FROM sales_order_pick_return r WHERE r.order_id = :o
                      AND r.batch_id IN (SELECT batch_id FROM sales_order_pick WHERE order_id = :o AND line_id = :l)) t
                JOIN batch b ON b.id = t.batch_id
                GROUP BY b.id, b.number, b.expiry_date HAVING sum(t.qty) > 0 ORDER BY b.expiry_date, b.id""")
                .param("o", orderId)
                .param("l", lineId)
                .query((rs, n) -> new PickedBatch(rs.getLong("id"), rs.getString("number"), rs.getDate("expiry_date").toLocalDate(), rs.getInt("qty")))
                .list();
    }

    private MarkWork work(long id, Actor actor) {
        record HeadRow(long id, String number, String customer, String status, long branchId, Integer markMinutes, String marker, Long markerId,
                Instant startedAt, Instant exportedAt) {}
        HeadRow h = jdbc.sql("""
                SELECT o.id, o.number, c.name AS customer, o.status, o.branch_id, o.mark_minutes, mk.full_name AS marker, o.marker_id, o.mark_started_at,
                       o.mark_exported_at
                FROM sales_order o JOIN counterparty c ON c.id = o.customer_id LEFT JOIN employee mk ON mk.id = o.marker_id WHERE o.id = :id""")
                .param("id", id)
                .query((rs, n) -> new HeadRow(rs.getLong("id"), rs.getString("number"), rs.getString("customer"), rs.getString("status"),
                        rs.getLong("branch_id"), Rows.intOrNull(rs, "mark_minutes"), rs.getString("marker"), (Long) rs.getObject("marker_id"),
                        instant(rs.getTimestamp("mark_started_at")), instant(rs.getTimestamp("mark_exported_at"))))
                .optional()
                .filter(x -> actor.canAccessBranch(x.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        List<MarkCode> codes = jdbc.sql(SELECT_CODE + """
                 FROM sales_order_mark m JOIN sales_order o ON o.id = m.order_id JOIN sales_order_line l ON l.id = m.line_id
                JOIN product p ON p.id = l.product_id JOIN employee e ON e.id = m.scanned_by
                WHERE m.order_id = :id AND m.status = 'ACTIVE' ORDER BY m.scanned_at DESC, m.id DESC""")
                .param("id", id)
                .query((rs, n) -> code(rs))
                .list();
        record ScanCount(long lineId, long batchId, int n) {}
        List<ScanCount> counts = jdbc.sql("""
                SELECT line_id, batch_id, sum(units)::int AS n FROM sales_order_mark WHERE order_id = :id AND status = 'ACTIVE' GROUP BY line_id, batch_id""")
                .param("id", id)
                .query((rs, n) -> new ScanCount(rs.getLong("line_id"), rs.getLong("batch_id"), rs.getInt("n")))
                .list();
        record LineRow(long id, int lineNo, String code, String name, String unit, int qty) {}
        List<LineRow> rows = jdbc.sql("""
                SELECT l.id, l.line_no, p.code, p.name, u.short_name AS unit, l.qty FROM sales_order_line l
                JOIN product p ON p.id = l.product_id JOIN unit u ON u.id = p.unit_id
                JOIN sales_order so ON so.id = l.order_id
                WHERE l.order_id = :id AND p.marked AND (so.repick_line_ids IS NULL OR l.id = ANY (so.repick_line_ids)) ORDER BY l.line_no""")
                .param("id", id)
                .query((rs, n) -> new LineRow(rs.getLong("id"), rs.getInt("line_no"), rs.getString("code"), rs.getString("name"), rs.getString("unit"),
                        rs.getInt("qty")))
                .list();
        List<MarkingModels.UnmarkedLine> unmarked = jdbc.sql("""
                SELECT l.id, l.line_no, p.code, p.name, u.short_name AS unit, l.qty,
                       EXISTS (SELECT 1 FROM sales_order_mark_confirm c WHERE c.line_id = l.id AND c.active) AS confirmed
                FROM sales_order_line l
                JOIN product p ON p.id = l.product_id JOIN unit u ON u.id = p.unit_id
                JOIN sales_order so ON so.id = l.order_id
                WHERE l.order_id = :id AND NOT p.marked AND (so.repick_line_ids IS NULL OR l.id = ANY (so.repick_line_ids)) ORDER BY l.line_no""")
                .param("id", id)
                .query((rs, n) -> new MarkingModels.UnmarkedLine(rs.getLong("id"), rs.getInt("line_no"), rs.getString("code"), rs.getString("name"),
                        rs.getString("unit"), rs.getInt("qty"), rs.getBoolean("confirmed")))
                .list();
        List<CodesOwners.LineOwner> owners = CodesOwners.lineOwners(jdbc, id);
        List<MarkLine> lines = new ArrayList<>();
        int scannedQty = 0;
        int neededQty = 0;
        boolean complete = true;
        for (LineRow r : rows) {
            List<MarkBatch> batches = new ArrayList<>();
            for (PickedBatch b : pickedBatches(id, r.id())) {
                int n = counts.stream().filter(c -> c.lineId() == r.id() && c.batchId() == b.batchId()).mapToInt(ScanCount::n).sum();
                batches.add(new MarkBatch(b.batchId(), b.number(), b.expiry(), b.qty(), n));
            }
            int scanned = counts.stream().filter(c -> c.lineId() == r.id()).mapToInt(ScanCount::n).sum();
            scannedQty += scanned;
            neededQty += r.qty();
            complete &= scanned == r.qty();
            CodesOwners.LineOwner lo = owners.stream().filter(x -> x.lineId() == r.id()).findFirst()
                    .orElseGet(() -> new CodesOwners.LineOwner(r.id(), CodesOwners.info(jdbc, id).owner(), false));
            lines.add(new MarkLine(r.id(), r.lineNo(), r.code(), r.name(), kindOf(r.unit()), r.qty(), scanned, batches, lo.owner(), lo.manual()));
        }
        int boxCodes = (int) codes.stream().filter(c -> c.kind() == MarkKind.AGGREGATE).count();
        int boxUnits = codes.stream().filter(c -> c.kind() == MarkKind.AGGREGATE).mapToInt(MarkCode::units).sum();
        int unitCodes = codes.size() - boxCodes;
        return new MarkWork(h.id(), h.number(), h.customer(), h.status(), h.markMinutes(), h.marker(), h.markerId(), h.startedAt(),
                deadline(h.startedAt(), h.markMinutes()), lines, unmarked, codes, boxCodes, boxUnits, unitCodes, scannedQty, neededQty,
                complete && unmarked.stream().allMatch(MarkingModels.UnmarkedLine::confirmed) && !(rows.isEmpty() && unmarked.isEmpty()),
                rows.isEmpty() && !unmarked.isEmpty(), h.exportedAt(), CodesOwners.mode(owners, CodesOwners.info(jdbc, id).owner()));
    }

    static MarkKind kindOf(String unitShortName) {
        return "dona".equalsIgnoreCase(unitShortName) ? MarkKind.UNIT : MarkKind.BOX;
    }

    /** Partiya: solishtirish kaliti bilan ({@link BatchKeys}); bonus partiya «-B» qoʻshimchasisiz ham mos. */
    static boolean sameBatch(String batchNumber, String scanned) {
        if (batchNumber == null || scanned == null) {
            return false;
        }
        String a = BatchKeys.key(batchNumber);
        String b = BatchKeys.key(scanned);
        return !b.isEmpty() && (a.equals(b) || a.equals(b + BatchKeys.BONUS_SUFFIX));
    }

    private static Instant deadline(Instant started, Integer minutes) {
        return started == null || minutes == null ? null : started.plusSeconds(minutes * 60L);
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
