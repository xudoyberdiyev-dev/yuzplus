package uz.yuzplus.inventory.temperature;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.notification.Notifications;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;

/**
 * TK-5 Harorat jurnali (GDP): ombor nuqtalari (sovutkich, xona) va kuniga 2 marta oʻlchov — ertalab (12:00 gacha) va kunduz
 * (12:00 dan keyin, Toshkent vaqti). Meʼyordan tashqarida sabab va chora majburiy, {@code temp.log} egalariga (filial doirasida —
 * Ombor mudiri, Filial rahbari, Direktor) xabar ketadi. Jurnal faqat qoʻshiladi; filial filtri — ombor filiali orqali.
 */
@Service
class TemperatureLog {

    static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    /** Ertalabki oʻlchov shu soatgacha, kunduzgisi — shu soatdan keyin. */
    static final int NOON = 12;
    static final int MAX_ROWS = 2000;
    static final int MAX_DAYS = 366;
    static final BigDecimal MIN = new BigDecimal("-40.0");
    static final BigDecimal MAX = new BigDecimal("60.0");
    static final String DEGREES = "^\\s*[-+−]?\\d{1,2}([.,]\\d)?\\s*$";

    record TempWarehouse(long id, String name, long branchId, String branchName) {}

    record TempReading(long id, long pointId, String point, long warehouseId, String warehouse,
            @Schema(description = "Harorat, °C («4.5»)") String valueC, @Schema(description = "Meʼyor (oʻlchov paytida), °C") String minC,
            String maxC, boolean outOfRange, @Schema(nullable = true) String reason, @Schema(nullable = true) String action,
            OffsetDateTime measuredAt, String by) {}

    record TempPoint(long id, long warehouseId, String name, @Schema(description = "Meʼyor, °C («2.0»)") String minC, String maxC,
            boolean active, @Schema(description = "Bugungi oʻlchovlar (vaqt boʻyicha)") List<TempReading> today,
            @Schema(description = "Ertalabki oʻlchov (12:00 gacha) bor") boolean morning,
            @Schema(description = "Kunduzgi oʻlchov (12:00 dan keyin) bor") boolean afternoon,
            @Schema(description = "Hozir oʻlchov kerak: ertalab — ertalabkisi yoʻq; kunduz — kunduzgisi yoʻq") boolean due) {}

    record TempPointsView(@Schema(nullable = true, description = "Tanlangan ombor (omborlar yoʻq boʻlsa — boʻsh)") Long warehouseId,
            List<TempWarehouse> warehouses, LocalDate today, @Schema(description = "Hozirgi navbat: MORNING yoki AFTERNOON") String slot,
            @Schema(description = "Ertalabki oʻlchovi qilinmagan faol nuqtalar (12:00 dan keyin)") int missedMorning, int due,
            List<TempPoint> points) {}

    record TempReadingsView(long warehouseId, LocalDate from, LocalDate to, int outOfRange, List<TempReading> rows, boolean truncated) {}

    record TempPointRequest(@NotNull(message = "{validation.required}") Long warehouseId,
            @NotBlank(message = "{validation.required}") @Size(max = 80) String name,
            @NotBlank(message = "{validation.required}") @Pattern(regexp = DEGREES, message = "{validation.temperature}") String minC,
            @NotBlank(message = "{validation.required}") @Pattern(regexp = DEGREES, message = "{validation.temperature}") String maxC,
            @Schema(nullable = true, description = "Boʻsh — faol") Boolean active) {}

    record TempReadingRequest(
            @NotBlank(message = "{validation.required}") @Pattern(regexp = DEGREES, message = "{validation.temperature}")
            @Schema(description = "Harorat, °C: −40…+60, bitta kasr xona («4.5» yoki «4,5»)") String valueC,
            @Size(max = 300) @Schema(nullable = true, description = "Meʼyordan tashqarida — majburiy") String reason,
            @Size(max = 300) @Schema(nullable = true, description = "Koʻrilgan chora — meʼyordan tashqarida majburiy") String action) {}

    private record PointRow(long id, long warehouseId, long branchId, String warehouse, String name, BigDecimal min, BigDecimal max,
            boolean active) {}

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final Notifications notifications;
    private final Clock clock;

    TemperatureLog(JdbcClient jdbc, AuditLog audit, Notifications notifications, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.notifications = notifications;
        this.clock = clock;
    }

    /** «4,5», «−3», «+8.0» → 4.5 / −3.0 / 8.0; oraliqdan tashqarida — xato. */
    static BigDecimal degrees(String raw) {
        if (raw == null || !raw.matches(DEGREES)) {
            throw YuzplusException.badRequest("temp.valueInvalid");
        }
        String s = raw.strip().replace(',', '.').replace('−', '-');
        BigDecimal v = new BigDecimal(s.startsWith("+") ? s.substring(1) : s).setScale(1, RoundingMode.HALF_UP);
        if (v.compareTo(MIN) < 0 || v.compareTo(MAX) > 0) {
            throw YuzplusException.badRequest("temp.valueInvalid");
        }
        return v;
    }

    static boolean outside(BigDecimal value, BigDecimal min, BigDecimal max) {
        return value.compareTo(min) < 0 || value.compareTo(max) > 0;
    }

    private static String text(BigDecimal v) {
        return v.setScale(1, RoundingMode.HALF_UP).toPlainString();
    }

    private static String clean(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private OffsetDateTime now() {
        return OffsetDateTime.now(clock).atZoneSameInstant(TASHKENT).toOffsetDateTime();
    }

    private List<TempWarehouse> warehouses(Actor actor) {
        return jdbc.sql("""
                SELECT w.id, w.name, b.id, b.name FROM warehouse w JOIN branch b ON b.id = w.branch_id
                WHERE w.active ORDER BY b.name, w.name, w.id""")
                .query((rs, n) -> new TempWarehouse(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getString(4))).list().stream()
                .filter(w -> actor.canAccessBranch(w.branchId()))
                .toList();
    }

    /** Ombor xodim filialida boʻlishi kerak; begona yoki yoʻq — 404 (borligi oshkor qilinmaydi). */
    private TempWarehouse warehouse(Actor actor, long warehouseId) {
        return jdbc.sql("SELECT w.id, w.name, b.id, b.name FROM warehouse w JOIN branch b ON b.id = w.branch_id WHERE w.id = :w")
                .param("w", warehouseId)
                .query((rs, n) -> new TempWarehouse(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getString(4))).optional()
                .filter(w -> actor.canAccessBranch(w.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    private PointRow point(Actor actor, long pointId, boolean lock) {
        return jdbc.sql("""
                SELECT t.id, t.warehouse_id, w.branch_id, w.name, t.name, t.min_c, t.max_c, t.active
                FROM temp_point t JOIN warehouse w ON w.id = t.warehouse_id WHERE t.id = :id""" + (lock ? " FOR UPDATE OF t" : ""))
                .param("id", pointId)
                .query((rs, n) -> new PointRow(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getString(5),
                        rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getBoolean(8))).optional()
                .filter(x -> actor.canAccessBranch(x.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    private static final String READING_SQL = """
            SELECT r.id, r.point_id, t.name AS point, w.id AS wid, w.name AS warehouse, r.value_c, r.min_c, r.max_c, r.out_of_range,
                   r.reason, r.action, r.measured_at, e.full_name
            FROM temp_reading r JOIN temp_point t ON t.id = r.point_id JOIN warehouse w ON w.id = t.warehouse_id
            JOIN employee e ON e.id = r.employee_id
            """;

    private static TempReading reading(ResultSet rs, int n) throws SQLException {
        return new TempReading(rs.getLong("id"), rs.getLong("point_id"), rs.getString("point"), rs.getLong("wid"), rs.getString("warehouse"),
                text(rs.getBigDecimal("value_c")), text(rs.getBigDecimal("min_c")), text(rs.getBigDecimal("max_c")),
                rs.getBoolean("out_of_range"), rs.getString("reason"), rs.getString("action"), offset(rs.getTimestamp("measured_at")),
                rs.getString("full_name"));
    }

    private static OffsetDateTime offset(Timestamp t) {
        return t.toInstant().atZone(TASHKENT).toOffsetDateTime();
    }

    @Transactional(readOnly = true)
    public TempPointsView points(Actor actor, Long requested) {
        List<TempWarehouse> all = warehouses(actor);
        OffsetDateTime now = now();
        LocalDate today = now.toLocalDate();
        boolean morningSlot = now.getHour() < NOON;
        String slot = morningSlot ? "MORNING" : "AFTERNOON";
        Long warehouseId = requested != null ? Long.valueOf(warehouse(actor, requested).id())
                : all.stream().filter(w -> actor.branchId() == null || w.branchId() == actor.branchId()).findFirst()
                        .or(() -> all.stream().findFirst()).map(TempWarehouse::id).orElse(null);
        if (warehouseId == null) {
            return new TempPointsView(null, all, today, slot, 0, 0, List.of());
        }
        List<PointRow> rows = jdbc.sql("""
                SELECT t.id, t.warehouse_id, w.branch_id, w.name, t.name, t.min_c, t.max_c, t.active
                FROM temp_point t JOIN warehouse w ON w.id = t.warehouse_id
                WHERE t.warehouse_id = :w ORDER BY NOT t.active, t.name, t.id""")
                .param("w", warehouseId)
                .query((rs, n) -> new PointRow(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getString(5),
                        rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getBoolean(8))).list();
        Map<Long, List<TempReading>> todays = new HashMap<>();
        OffsetDateTime dayStart = today.atStartOfDay(TASHKENT).toOffsetDateTime();
        jdbc.sql(READING_SQL + " WHERE t.warehouse_id = :w AND r.measured_at >= :f AND r.measured_at < :t ORDER BY r.measured_at, r.id")
                .param("w", warehouseId)
                .param("f", dayStart)
                .param("t", dayStart.plusDays(1))
                .query(TemperatureLog::reading).list()
                .forEach(r -> todays.computeIfAbsent(r.pointId(), k -> new ArrayList<>()).add(r));
        List<TempPoint> points = new ArrayList<>();
        int missed = 0;
        int due = 0;
        for (PointRow p : rows) {
            List<TempReading> list = todays.getOrDefault(p.id(), List.of());
            boolean morning = list.stream().anyMatch(r -> r.measuredAt().getHour() < NOON);
            boolean afternoon = list.stream().anyMatch(r -> r.measuredAt().getHour() >= NOON);
            boolean isDue = p.active() && (morningSlot ? !morning : !afternoon);
            if (p.active() && !morningSlot && !morning) {
                missed++;
            }
            if (isDue) {
                due++;
            }
            points.add(new TempPoint(p.id(), p.warehouseId(), p.name(), text(p.min()), text(p.max()), p.active(), List.copyOf(list), morning,
                    afternoon, isDue));
        }
        return new TempPointsView(warehouseId, all, today, slot, missed, due, points);
    }

    @Transactional
    public TempPoint create(Actor actor, TempPointRequest req) {
        TempWarehouse w = warehouse(actor, req.warehouseId());
        BigDecimal min = degrees(req.minC());
        BigDecimal max = degrees(req.maxC());
        if (min.compareTo(max) >= 0) {
            throw YuzplusException.badRequest("temp.rangeInvalid");
        }
        String name = req.name().strip();
        requireFreeName(w.id(), name, null);
        long id;
        try {
            id = jdbc.sql("""
                    INSERT INTO temp_point (warehouse_id, name, min_c, max_c, active) VALUES (:w, :n, :min, :max, :a) RETURNING id""")
                    .param("w", w.id()).param("n", name).param("min", min).param("max", max)
                    .param("a", req.active() == null || req.active())
                    .query(Long.class).single();
        } catch (DuplicateKeyException e) {
            // Parallel soʻrov tekshiruvdan oʻtib ketgan — unique indeks (temp_point_name_uq) ushlaydi
            throw YuzplusException.conflict("temp.nameTaken", name);
        }
        audit.record(AuditEntry.of("temp.point", "temp_point", id).change(null, pointMap(w.id(), name, min, max,
                req.active() == null || req.active())), actor);
        return single(actor, id);
    }

    @Transactional
    public TempPoint update(Actor actor, long id, TempPointRequest req) {
        PointRow p = point(actor, id, true);
        if (p.warehouseId() != req.warehouseId()) {
            throw YuzplusException.badRequest("temp.warehouseFixed");
        }
        BigDecimal min = degrees(req.minC());
        BigDecimal max = degrees(req.maxC());
        if (min.compareTo(max) >= 0) {
            throw YuzplusException.badRequest("temp.rangeInvalid");
        }
        String name = req.name().strip();
        requireFreeName(p.warehouseId(), name, id);
        boolean active = req.active() == null ? p.active() : req.active();
        try {
            jdbc.sql("UPDATE temp_point SET name = :n, min_c = :min, max_c = :max, active = :a, updated_at = now() WHERE id = :id")
                    .param("n", name).param("min", min).param("max", max).param("a", active).param("id", id).update();
        } catch (DuplicateKeyException e) {
            throw YuzplusException.conflict("temp.nameTaken", name);
        }
        audit.record(AuditEntry.of("temp.point", "temp_point", id)
                .change(pointMap(p.warehouseId(), p.name(), p.min(), p.max(), p.active()), pointMap(p.warehouseId(), name, min, max, active)),
                actor);
        return single(actor, id);
    }

    private void requireFreeName(long warehouseId, String name, Long except) {
        boolean taken = jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM temp_point WHERE warehouse_id = :w AND lower(btrim(name)) = lower(:n)
                               AND (CAST(:x AS BIGINT) IS NULL OR id <> :x))""")
                .param("w", warehouseId).param("n", name).param("x", except).query(Boolean.class).single();
        if (taken) {
            throw YuzplusException.conflict("temp.nameTaken", name);
        }
    }

    private static Map<String, Object> pointMap(long warehouseId, String name, BigDecimal min, BigDecimal max, boolean active) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("warehouseId", warehouseId);
        m.put("name", name);
        m.put("minC", text(min));
        m.put("maxC", text(max));
        m.put("active", active);
        return m;
    }

    private TempPoint single(Actor actor, long id) {
        PointRow p = point(actor, id, false);
        OffsetDateTime dayStart = now().toLocalDate().atStartOfDay(TASHKENT).toOffsetDateTime();
        List<TempReading> list = jdbc.sql(READING_SQL + " WHERE r.point_id = :p AND r.measured_at >= :f AND r.measured_at < :t ORDER BY r.measured_at, r.id")
                .param("p", id).param("f", dayStart).param("t", dayStart.plusDays(1))
                .query(TemperatureLog::reading).list();
        boolean morning = list.stream().anyMatch(r -> r.measuredAt().getHour() < NOON);
        boolean afternoon = list.stream().anyMatch(r -> r.measuredAt().getHour() >= NOON);
        boolean morningSlot = now().getHour() < NOON;
        return new TempPoint(p.id(), p.warehouseId(), p.name(), text(p.min()), text(p.max()), p.active(), list, morning, afternoon,
                p.active() && (morningSlot ? !morning : !afternoon));
    }

    @Transactional
    public TempReading record(Actor actor, long pointId, TempReadingRequest req) {
        PointRow p = point(actor, pointId, true);
        if (!p.active()) {
            throw YuzplusException.conflict("temp.pointInactive", p.name());
        }
        BigDecimal value = degrees(req.valueC());
        boolean out = outside(value, p.min(), p.max());
        String reason = out ? clean(req.reason()) : null;
        String action = out ? clean(req.action()) : null;
        if (out && (reason == null || action == null)) {
            throw YuzplusException.badRequest("temp.reasonRequired", text(p.min()), text(p.max()));
        }
        long id = jdbc.sql("""
                INSERT INTO temp_reading (point_id, value_c, min_c, max_c, out_of_range, reason, action, employee_id)
                VALUES (:p, :v, :min, :max, :o, :r, :a, :e) RETURNING id""")
                .param("p", pointId).param("v", value).param("min", p.min()).param("max", p.max()).param("o", out)
                .param("r", reason).param("a", action).param("e", actor.employeeId())
                .query(Long.class).single();
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("pointId", pointId);
        after.put("valueC", text(value));
        after.put("outOfRange", out);
        audit.record(AuditEntry.of("temp.reading", "temp_reading", id).change(null, after), actor);
        TempReading r = jdbc.sql(READING_SQL + " WHERE r.id = :id").param("id", id).query(TemperatureLog::reading).single();
        if (out) {
            notifications.notify("temp.log", p.branchId(), List.of(), notifications.message("temp.alert", "temp.outOfRange",
                    "/temperature?warehouseId=" + p.warehouseId(), "temp.reading:" + id, p.name(), p.warehouse(), r.valueC(), r.minC(),
                    r.maxC(), reason, action, r.by()));
        }
        return r;
    }

    @Transactional(readOnly = true)
    public TempReadingsView journal(Actor actor, long warehouseId, LocalDate from, LocalDate to) {
        TempWarehouse w = warehouse(actor, warehouseId);
        LocalDate t = to == null ? now().toLocalDate() : to;
        LocalDate f = from == null ? t.minusDays(29) : from;
        if (f.isAfter(t) || ChronoUnit.DAYS.between(f, t) >= MAX_DAYS) {
            throw YuzplusException.badRequest("temp.periodInvalid", MAX_DAYS);
        }
        List<TempReading> rows = jdbc.sql(READING_SQL + """
                 WHERE t.warehouse_id = :w AND r.measured_at >= :f AND r.measured_at < :t
                ORDER BY r.measured_at DESC, r.id DESC LIMIT :lim""")
                .param("w", w.id())
                .param("f", f.atStartOfDay(TASHKENT).toOffsetDateTime())
                .param("t", t.plusDays(1).atStartOfDay(TASHKENT).toOffsetDateTime())
                .param("lim", MAX_ROWS + 1)
                .query(TemperatureLog::reading).list();
        boolean truncated = rows.size() > MAX_ROWS;
        List<TempReading> out = truncated ? List.copyOf(rows.subList(0, MAX_ROWS)) : rows;
        int bad = (int) out.stream().filter(TempReading::outOfRange).count();
        return new TempReadingsView(w.id(), f, t, bad, out, truncated);
    }

    String warehouseName(Actor actor, long warehouseId) {
        return warehouse(actor, warehouseId).name();
    }
}
