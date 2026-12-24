package uz.yuzplus.identity.asset;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.identity.security.YuzplusPrincipal;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;

/**
 * V2-M1 Inventar — korxona mol-mulki (amortizatsiyasiz oddiy roʻyxat). Har buyum filialga tegishli: filial doirasi serverda
 * (begona filial buyumi — 404). Masʼul xodimga topshirish, qaytarish, holat va hisobdan chiqarish — buyum qatori qulflanib
 * ({@code FOR UPDATE} + {@code version}) jurnal yozuvi bilan bitta tranzaksiyada; jurnal faqat qoʻshiladi (bazada trigger).
 */
@Service
class Assets {

    static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    static final int MAX_ROWS = 1000;
    static final int MAX_EXPORT_ROWS = 50_000;
    static final String MONEY = "^\\s*\\d{1,16}([.,]\\d{1,2})?\\s*$";
    static final Set<String> STATUSES = Set.of("IN_USE", "REPAIR", "WRITTEN_OFF");

    record AssetRow(long id, String invNumber, String name, String category,
            @Schema(description = "Qiymati, soʻm («1250000.00»)") String cost,
            @Schema(nullable = true) LocalDate purchasedOn, long branchId, String branchName, @Schema(nullable = true) String room,
            @Schema(nullable = true, description = "Joriy masʼul xodim") Long holderId, @Schema(nullable = true) String holderName,
            @Schema(description = "IN_USE — ishlayapti, REPAIR — taʼmirda, WRITTEN_OFF — hisobdan chiqarilgan") String status,
            @Schema(nullable = true) String note, @Schema(nullable = true) String writtenOffReason,
            @Schema(nullable = true) OffsetDateTime writtenOffAt, long version) {}

    record AssetBranch(long id, String name) {}

    record AssetListView(List<AssetRow> rows, @Schema(description = "Filial doirasidagi barcha toifalar (filtr uchun)") List<String> categories,
            @Schema(description = "Xodim koʻra oladigan filiallar (shakl va filtr uchun)") List<AssetBranch> branches, boolean truncated,
            @Schema(description = "Filtrga mos barcha buyumlar soni (roʻyxat qisqartirilgan boʻlsa ham)") long totalCount,
            @Schema(description = "Filtrga mos barcha buyumlar qiymati jami, soʻm («1250000.00»)") String totalCost) {}

    record AssetMovement(long id, @Schema(description = "ISSUE — topshirildi, RETURN — qaytarildi, STATUS — holat, WRITE_OFF — hisobdan chiqarildi")
            String kind, @Schema(nullable = true, description = "Qabul qilgan xodim (ISSUE)") Long employeeId,
            @Schema(nullable = true) String employeeName, @Schema(nullable = true, description = "Oldingi masʼul") Long prevEmployeeId,
            @Schema(nullable = true) String prevEmployeeName, @Schema(nullable = true) String statusFrom,
            @Schema(nullable = true) String statusTo, @Schema(nullable = true) String note, String by, OffsetDateTime at) {}

    record AssetCard(AssetRow asset, @Schema(description = "Harakatlar tarixi (yangisi birinchi)") List<AssetMovement> history) {}

    record AssetHolderOption(long id, String fullName, String roleName, @Schema(nullable = true) String branchName,
            @Schema(nullable = true) Long branchId, @Schema(description = "Barcha filiallar xodimi — har filial buyumini olishi mumkin")
            boolean allBranches) {}

    record AssetRequest(@NotBlank(message = "{validation.required}") @Size(max = 40) String invNumber,
            @NotBlank(message = "{validation.required}") @Size(max = 200) String name,
            @NotBlank(message = "{validation.required}") @Size(max = 80) String category,
            @NotBlank(message = "{validation.required}") @Size(max = 40)
            @Schema(description = "Qiymati, soʻm («1250000.50», «1250000,50» yoki «1 250 000,50»); tekshiruv boʻsh joylar olib tashlangach")
            String cost,
            @Schema(nullable = true) LocalDate purchasedOn, @NotNull(message = "{validation.required}") Long branchId,
            @Size(max = 120) @Schema(nullable = true, description = "Xona / joy") String room,
            @Size(max = 500) @Schema(nullable = true) String note,
            @Schema(nullable = true, description = "Tahrirda majburiy — kartadagi version") Long version) {}

    record AssetIssueRequest(@NotNull(message = "{validation.required}") Long employeeId,
            @Size(max = 300) @Schema(nullable = true) String note, @NotNull(message = "{validation.required}") Long version) {}

    record AssetReturnRequest(@Size(max = 300) @Schema(nullable = true) String note,
            @NotNull(message = "{validation.required}") Long version) {}

    record AssetStatusRequest(@NotBlank(message = "{validation.required}") @Schema(description = "IN_USE yoki REPAIR") String status,
            @Size(max = 300) @Schema(nullable = true) String note, @NotNull(message = "{validation.required}") Long version) {}

    record AssetWriteOffRequest(@NotBlank(message = "{validation.required}") @Size(max = 300) String reason,
            @NotNull(message = "{validation.required}") Long version) {}

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final Clock clock;

    Assets(JdbcClient jdbc, AuditLog audit, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    private static final String SELECT = """
            SELECT a.id, a.inv_number, a.name, a.category, a.cost, a.purchased_on, a.branch_id, b.name AS branch_name, a.room,
                   a.holder_id, h.full_name AS holder_name, a.status, a.note, a.written_off_reason, a.written_off_at, a.version
            FROM asset a JOIN branch b ON b.id = a.branch_id LEFT JOIN employee h ON h.id = a.holder_id
            """;

    private static AssetRow row(ResultSet rs, int n) throws SQLException {
        OffsetDateTime off = rs.getObject("written_off_at", OffsetDateTime.class);
        return new AssetRow(rs.getLong("id"), rs.getString("inv_number"), rs.getString("name"), rs.getString("category"),
                rs.getBigDecimal("cost").setScale(Money.SCALE, Money.ROUNDING).toPlainString(),
                rs.getObject("purchased_on", LocalDate.class), rs.getLong("branch_id"), rs.getString("branch_name"), rs.getString("room"),
                (Long) rs.getObject("holder_id"), rs.getString("holder_name"), rs.getString("status"), rs.getString("note"),
                rs.getString("written_off_reason"), off == null ? null : off.atZoneSameInstant(TASHKENT).toOffsetDateTime(),
                rs.getLong("version"));
    }

    /** «1 250 000,5» → 1250000.50; manfiy yoki notoʻgʻri — xato. */
    static BigDecimal money(String raw) {
        String s = raw == null ? "" : raw.replace(" ", "").replace("\u00A0", "").replace("\u202F", "");
        if (!s.matches(MONEY)) {
            throw YuzplusException.badRequest("validation.money");
        }
        return new BigDecimal(s.strip().replace(',', '.')).setScale(Money.SCALE, Money.ROUNDING);
    }

    static String clean(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    /** Filial doirasi SQL sharti: barcha filiallar — hammasi, aks holda faqat oʻz filiali (biriktirilmagan — hech narsa). */
    private static String scope(Actor actor) {
        return actor.allBranches() ? "true" : "a.branch_id = " + (actor.branchId() == null ? -1L : actor.branchId());
    }

    /** Roʻyxat filtri (roʻyxat va Excel eksporti uchun bir xil): filial doirasi + holat, toifa, masʼul, qidiruv. */
    private record Filter(Actor scoped, String where, Map<String, Object> params) {}

    private static Filter filter(Actor actor, String q, String status, String category, Long branchId, Long holderId) {
        Actor scoped = actor.scopedTo(branchId);
        String query = clean(q);
        String st = clean(status);
        if (st != null && !STATUSES.contains(st)) {
            throw YuzplusException.badRequest("assets.statusInvalid");
        }
        String where = " WHERE " + scope(scoped) + """
                 AND (CAST(:st AS VARCHAR) IS NULL OR a.status = :st)
                 AND (CAST(:cat AS VARCHAR) IS NULL OR lower(a.category) = lower(:cat))
                 AND (CAST(:h AS BIGINT) IS NULL OR a.holder_id = :h)
                 AND (CAST(:q AS VARCHAR) IS NULL OR a.name ILIKE '%' || :q || '%' OR a.inv_number ILIKE '%' || :q || '%'
                      OR a.room ILIKE '%' || :q || '%' OR h.full_name ILIKE '%' || :q || '%')
                """;
        Map<String, Object> params = new HashMap<>();
        params.put("st", st);
        params.put("cat", clean(category));
        params.put("h", holderId);
        params.put("q", query == null ? null : query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_"));
        return new Filter(scoped, where, params);
    }

    /** Excel eksporti qatorlari; {@code truncated} — filtrga {@code limit} dan koʻp buyum mos keldi (faylda faqat birinchilari). */
    record AssetExport(List<AssetRow> rows, int limit, boolean truncated) {}

    /** Excel eksporti: roʻyxat bilan bir xil filtr va tartib, ≤ {@link #MAX_EXPORT_ROWS} qator. */
    @Transactional(readOnly = true)
    public AssetExport exportRows(Actor actor, String q, String status, String category, Long branchId, Long holderId) {
        return exportRows(actor, q, status, category, branchId, holderId, MAX_EXPORT_ROWS);
    }

    /** {@code limit + 1} qator olinadi: ortiqchasi boʻlsa — kesilgan deb belgilanadi (jim kesilmasin). */
    AssetExport exportRows(Actor actor, String q, String status, String category, Long branchId, Long holderId, int limit) {
        Filter f = filter(actor, q, status, category, branchId, holderId);
        List<AssetRow> rows = jdbc.sql(SELECT + f.where() + " ORDER BY a.status = 'WRITTEN_OFF', a.inv_number, a.id LIMIT :lim")
                .params(f.params()).param("lim", limit + 1)
                .query(Assets::row).list();
        boolean truncated = rows.size() > limit;
        return new AssetExport(truncated ? List.copyOf(rows.subList(0, limit)) : rows, limit, truncated);
    }

    @Transactional(readOnly = true)
    public AssetListView list(Actor actor, String q, String status, String category, Long branchId, Long holderId) {
        Filter f = filter(actor, q, status, category, branchId, holderId);
        Actor scoped = f.scoped();
        String where = f.where();
        Map<String, Object> params = f.params();
        List<AssetRow> rows = jdbc.sql(SELECT + where + " ORDER BY a.status = 'WRITTEN_OFF', a.inv_number, a.id LIMIT :lim")
                .params(params).param("lim", MAX_ROWS + 1)
                .query(Assets::row).list();
        // Sarlavhadagi jami — butun filtr boʻyicha (roʻyxat ≤ 1000 qator bilan cheklansa ham toʻgʻri), BigDecimal
        record Total(long count, BigDecimal cost) {}
        Total total = jdbc.sql("SELECT count(*), COALESCE(SUM(a.cost), 0) FROM asset a LEFT JOIN employee h ON h.id = a.holder_id" + where)
                .params(params)
                .query((rs, n) -> new Total(rs.getLong(1), rs.getBigDecimal(2))).single();
        List<String> categories = jdbc.sql("SELECT DISTINCT a.category FROM asset a WHERE " + scope(scoped) + " ORDER BY 1")
                .query(String.class).list();
        List<AssetBranch> branches = jdbc.sql("SELECT id, name FROM branch ORDER BY name, id")
                .query((rs, n) -> new AssetBranch(rs.getLong(1), rs.getString(2))).list().stream()
                .filter(x -> actor.canAccessBranch(x.id()))
                .toList();
        boolean truncated = rows.size() > MAX_ROWS;
        return new AssetListView(truncated ? List.copyOf(rows.subList(0, MAX_ROWS)) : rows, categories, branches, truncated,
                total.count(), total.cost().setScale(Money.SCALE, Money.ROUNDING).toPlainString());
    }

    /** Buyum filial doirasida boʻlishi kerak; begona yoki yoʻq — 404 (borligi oshkor qilinmaydi). */
    private AssetRow find(Actor actor, long id, boolean lock) {
        return jdbc.sql(SELECT + " WHERE a.id = :id" + (lock ? " FOR UPDATE OF a" : ""))
                .param("id", id)
                .query(Assets::row).optional()
                .filter(a -> actor.canAccessBranch(a.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    /** Oʻzgartirish uchun: qulf, version mosligi va hisobdan chiqarilmaganligi. */
    private AssetRow lockForChange(Actor actor, long id, long version) {
        AssetRow a = find(actor, id, true);
        if (a.version() != version) {
            throw YuzplusException.conflict("assets.stale");
        }
        if ("WRITTEN_OFF".equals(a.status())) {
            throw YuzplusException.conflict("assets.writtenOff", a.invNumber());
        }
        return a;
    }

    @Transactional(readOnly = true)
    public AssetCard card(Actor actor, long id) {
        return new AssetCard(find(actor, id, false), history(id));
    }

    private List<AssetMovement> history(long assetId) {
        return jdbc.sql("""
                SELECT m.id, m.kind, m.employee_id, e.full_name AS employee_name, m.prev_employee_id, p.full_name AS prev_name,
                       m.status_from, m.status_to, m.note, bye.full_name AS by_name, m.moved_at
                FROM asset_movement m JOIN employee bye ON bye.id = m.by_id
                LEFT JOIN employee e ON e.id = m.employee_id LEFT JOIN employee p ON p.id = m.prev_employee_id
                WHERE m.asset_id = :a ORDER BY m.moved_at DESC, m.id DESC""")
                .param("a", assetId)
                .query((rs, n) -> new AssetMovement(rs.getLong("id"), rs.getString("kind"), (Long) rs.getObject("employee_id"),
                        rs.getString("employee_name"), (Long) rs.getObject("prev_employee_id"), rs.getString("prev_name"),
                        rs.getString("status_from"), rs.getString("status_to"), rs.getString("note"), rs.getString("by_name"),
                        rs.getObject("moved_at", OffsetDateTime.class).atZoneSameInstant(TASHKENT).toOffsetDateTime()))
                .list();
    }

    private void requireBranch(Actor actor, long branchId) {
        boolean exists = jdbc.sql("SELECT EXISTS (SELECT 1 FROM branch WHERE id = :b)").param("b", branchId).query(Boolean.class).single();
        if (!exists || !actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
    }

    private void requireFreeNumber(String number, Long except) {
        boolean taken = jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM asset WHERE lower(btrim(inv_number)) = lower(:n) AND (CAST(:x AS BIGINT) IS NULL OR id <> :x))""")
                .param("n", number).param("x", except).query(Boolean.class).single();
        if (taken) {
            throw YuzplusException.conflict("assets.numberTaken", number);
        }
    }

    private LocalDate purchased(LocalDate d) {
        if (d != null && d.isAfter(LocalDate.now(clock.withZone(TASHKENT)))) {
            throw YuzplusException.badRequest("assets.dateFuture");
        }
        return d;
    }

    private static Map<String, Object> snapshot(String number, String name, String category, BigDecimal cost, LocalDate purchasedOn,
            long branchId, String room, String note) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("invNumber", number);
        m.put("name", name);
        m.put("category", category);
        m.put("cost", cost.toPlainString());
        m.put("purchasedOn", purchasedOn == null ? null : purchasedOn.toString());
        m.put("branchId", branchId);
        m.put("room", room);
        m.put("note", note);
        return m;
    }

    @Transactional
    public AssetCard create(Actor actor, AssetRequest req) {
        requireBranch(actor, req.branchId());
        String number = req.invNumber().strip();
        requireFreeNumber(number, null);
        BigDecimal cost = money(req.cost());
        String name = req.name().strip();
        String category = req.category().strip();
        String room = clean(req.room());
        String note = clean(req.note());
        LocalDate date = purchased(req.purchasedOn());
        long id;
        try {
            id = jdbc.sql("""
                    INSERT INTO asset (inv_number, name, category, cost, purchased_on, branch_id, room, note)
                    VALUES (:n, :name, :cat, :cost, :d, :b, :room, :note) RETURNING id""")
                    .param("n", number).param("name", name).param("cat", category).param("cost", cost).param("d", date)
                    .param("b", req.branchId()).param("room", room).param("note", note)
                    .query(Long.class).single();
        } catch (DuplicateKeyException e) {
            throw YuzplusException.conflict("assets.numberTaken", number);
        }
        audit.record(AuditEntry.of("asset.create", "asset", id)
                .change(null, snapshot(number, name, category, cost, date, req.branchId(), room, note)), actor);
        return card(actor, id);
    }

    @Transactional
    public AssetCard update(Actor actor, long id, AssetRequest req) {
        if (req.version() == null) {
            throw YuzplusException.badRequest("validation.required");
        }
        AssetRow a = lockForChange(actor, id, req.version());
        if (a.branchId() != req.branchId()) {
            requireBranch(actor, req.branchId());
            // Masʼul yangi filialga ruxsat etilgan boʻlishi shart (issue() qoidasi): aks holda avval buyumni qaytarib olish kerak
            if (a.holderId() != null && !holderFitsBranch(a.holderId(), req.branchId())) {
                throw YuzplusException.conflict("assets.returnFirst");
            }
        }
        String number = req.invNumber().strip();
        requireFreeNumber(number, id);
        BigDecimal cost = money(req.cost());
        String name = req.name().strip();
        String category = req.category().strip();
        String room = clean(req.room());
        String note = clean(req.note());
        LocalDate date = purchased(req.purchasedOn());
        try {
            jdbc.sql("""
                    UPDATE asset SET inv_number = :n, name = :name, category = :cat, cost = :cost, purchased_on = :d, branch_id = :b,
                           room = :room, note = :note, updated_at = now(), version = version + 1
                    WHERE id = :id""")
                    .param("n", number).param("name", name).param("cat", category).param("cost", cost).param("d", date)
                    .param("b", req.branchId()).param("room", room).param("note", note).param("id", id)
                    .update();
        } catch (DuplicateKeyException e) {
            throw YuzplusException.conflict("assets.numberTaken", number);
        }
        audit.record(AuditEntry.of("asset.update", "asset", id).change(
                snapshot(a.invNumber(), a.name(), a.category(), new BigDecimal(a.cost()), a.purchasedOn(), a.branchId(), a.room(), a.note()),
                snapshot(number, name, category, cost, date, req.branchId(), room, note)), actor);
        return card(actor, id);
    }

    /** {@code grant} — «Barcha filiallar» belgisi (koʻrinish xodimlar roʻyxati bilan bir xil); {@code allBranches} — amaldagi (rol yoki belgi). */
    private record Holder(long id, String name, String status, Long branchId, boolean grant, boolean allBranches) {}

    /** Xodim koʻrinishi xodimlar roʻyxati bilan bir xil: oʻz filiali yoki «Barcha filiallar» xodimi; begona — 404. */
    private Holder holder(Actor actor, long employeeId) {
        return jdbc.sql("SELECT e.id, e.full_name, e.status, e.branch_id, e.all_branches, r.code FROM employee e JOIN role r ON r.id = e.role_id WHERE e.id = :e")
                .param("e", employeeId)
                .query((rs, n) -> new Holder(rs.getLong(1), rs.getString(2), rs.getString(3), (Long) rs.getObject(4), rs.getBoolean(5),
                        YuzplusPrincipal.allBranches(rs.getString(6), rs.getBoolean(5))))
                .optional()
                .filter(h -> actor.allBranches() || h.grant() || (h.branchId() != null && actor.canAccessBranch(h.branchId())))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    /** Xodim shu filial xodimi yoki «Barcha filiallar» xodimimi (koʻrinish filtrisiz — mavjud masʼulni tekshirish uchun). */
    private boolean holderFitsBranch(long employeeId, long branchId) {
        return jdbc.sql("SELECT e.branch_id, e.all_branches, r.code FROM employee e JOIN role r ON r.id = e.role_id WHERE e.id = :e")
                .param("e", employeeId)
                .query((rs, n) -> {
                    Long b = (Long) rs.getObject(1);
                    return YuzplusPrincipal.allBranches(rs.getString(3), rs.getBoolean(2)) || (b != null && b == branchId);
                })
                .optional()
                .orElse(false);
    }

    private void bump(long id, Long holderId, String status) {
        jdbc.sql("UPDATE asset SET holder_id = :h, status = :s, updated_at = now(), version = version + 1 WHERE id = :id")
                .param("h", holderId).param("s", status).param("id", id).update();
    }

    private void movement(long assetId, String kind, Long employeeId, Long prevId, String from, String to, String note, Actor actor) {
        jdbc.sql("""
                INSERT INTO asset_movement (asset_id, kind, employee_id, prev_employee_id, status_from, status_to, note, by_id)
                VALUES (:a, :k, :e, :p, :f, :t, :n, :by)""")
                .param("a", assetId).param("k", kind).param("e", employeeId).param("p", prevId).param("f", from).param("t", to)
                .param("n", note).param("by", actor.employeeId())
                .update();
    }

    @Transactional
    public AssetCard issue(Actor actor, long id, AssetIssueRequest req) {
        AssetRow a = lockForChange(actor, id, req.version());
        Holder h = holder(actor, req.employeeId());
        if (!"ACTIVE".equals(h.status())) {
            throw YuzplusException.conflict("assets.holderInactive", h.name());
        }
        // Buyum filiali xodimiga yoki «Barcha filiallar» xodimiga topshiriladi (boshqa filial xodimi — buyumni avval koʻchiring)
        if (!h.allBranches() && (h.branchId() == null || h.branchId() != a.branchId())) {
            throw YuzplusException.badRequest("assets.holderBranch", h.name(), a.branchName());
        }
        if (a.holderId() != null && a.holderId() == h.id()) {
            throw YuzplusException.conflict("assets.alreadyHolder", h.name());
        }
        String note = clean(req.note());
        movement(id, "ISSUE", h.id(), a.holderId(), null, null, note, actor);
        bump(id, h.id(), a.status());
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("holderId", a.holderId());
        audit.record(AuditEntry.of("asset.issue", "asset", id).change(before, Map.of("holderId", h.id())), actor);
        return card(actor, id);
    }

    @Transactional
    public AssetCard giveBack(Actor actor, long id, AssetReturnRequest req) {
        AssetRow a = lockForChange(actor, id, req.version());
        if (a.holderId() == null) {
            throw YuzplusException.conflict("assets.noHolder", a.invNumber());
        }
        movement(id, "RETURN", null, a.holderId(), null, null, clean(req.note()), actor);
        bump(id, null, a.status());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("holderId", null);
        audit.record(AuditEntry.of("asset.return", "asset", id).change(Map.of("holderId", a.holderId()), after), actor);
        return card(actor, id);
    }

    @Transactional
    public AssetCard status(Actor actor, long id, AssetStatusRequest req) {
        String to = req.status().strip();
        if (!"IN_USE".equals(to) && !"REPAIR".equals(to)) {
            throw YuzplusException.badRequest("assets.statusInvalid");
        }
        AssetRow a = lockForChange(actor, id, req.version());
        if (a.status().equals(to)) {
            throw YuzplusException.conflict("assets.statusSame");
        }
        movement(id, "STATUS", null, null, a.status(), to, clean(req.note()), actor);
        bump(id, a.holderId(), to);
        audit.record(AuditEntry.of("asset.status", "asset", id).change(Map.of("status", a.status()), Map.of("status", to)), actor);
        return card(actor, id);
    }

    /** Hisobdan chiqarish: masʼul boʻlsa avval qaytarish yozuvi, soʻng WRITE_OFF; shundan keyin buyum oʻzgartirilmaydi (trigger). */
    @Transactional
    public AssetCard writeOff(Actor actor, long id, AssetWriteOffRequest req) {
        AssetRow a = lockForChange(actor, id, req.version());
        String reason = clean(req.reason());
        if (reason == null) {
            throw YuzplusException.badRequest("validation.required");
        }
        if (a.holderId() != null) {
            movement(id, "RETURN", null, a.holderId(), null, null, null, actor);
        }
        movement(id, "WRITE_OFF", null, null, a.status(), "WRITTEN_OFF", reason, actor);
        jdbc.sql("""
                UPDATE asset SET holder_id = NULL, status = 'WRITTEN_OFF', written_off_reason = :r, written_off_at = now(),
                       updated_at = now(), version = version + 1 WHERE id = :id""")
                .param("r", reason).param("id", id).update();
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", a.status());
        before.put("holderId", a.holderId());
        audit.record(AuditEntry.of("asset.writeOff", "asset", id).change(before, Map.of("status", "WRITTEN_OFF")).withReason(reason), actor);
        return card(actor, id);
    }

    /** Xodimdagi buyumlar (xodim kartasi, ishdan ketishda): xodim koʻrinmasa — 404; faqat filial doirasidagi buyumlar. */
    @Transactional(readOnly = true)
    public List<AssetRow> byEmployee(Actor actor, long employeeId) {
        Holder h = holder(actor, employeeId);
        return jdbc.sql(SELECT + " WHERE a.holder_id = :e AND " + scope(actor) + " ORDER BY a.inv_number, a.id")
                .param("e", h.id())
                .query(Assets::row).list();
    }

    private record HolderRow(AssetHolderOption option, Long branchId, boolean grant) {}

    /** Topshirish uchun faol xodimlar (filial doirasi xodimlar roʻyxati bilan bir xil). */
    @Transactional(readOnly = true)
    public List<AssetHolderOption> holders(Actor actor) {
        return jdbc.sql("""
                SELECT e.id, e.full_name, r.name, b.name, e.branch_id, e.all_branches, r.code
                FROM employee e JOIN role r ON r.id = e.role_id LEFT JOIN branch b ON b.id = e.branch_id
                WHERE e.status = 'ACTIVE' ORDER BY e.full_name, e.id""")
                .query((rs, n) -> {
                    boolean all = YuzplusPrincipal.allBranches(rs.getString(7), rs.getBoolean(6));
                    Long branch = (Long) rs.getObject(5);
                    return new HolderRow(new AssetHolderOption(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), branch, all),
                            branch, rs.getBoolean(6));
                })
                .list().stream()
                .filter(h -> actor.allBranches() || h.grant() || (h.branchId() != null && actor.canAccessBranch(h.branchId())))
                .map(HolderRow::option)
                .toList();
    }
}
