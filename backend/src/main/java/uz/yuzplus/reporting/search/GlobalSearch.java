package uz.yuzplus.reporting.search;

import io.swagger.v3.oas.annotations.media.Schema;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.text.SearchText;

/**
 * Ctrl+K universal qidiruv (SPEC 4 «Umumiy»): hujjatlar (raqam bo'yicha — buyurtma (sotuv SV va HF raqami bilan ham), kirim, NO, reys, QM, QY, HC,
 * inventarizatsiya, ko'chirish, MT, YT; prototip cmdData), mahsulotlar, kontragentlar, xodimlar.
 * Har guruh — faqat ruxsati borlarga; hujjatlar — filial doirasida (SPEC 13). Lotin/kirill farqsiz ({@link SearchText}).
 * Har guruhdan ko'pi bilan {@value #PER_GROUP} ta. Tannarx va summalar qaytarilmaydi.
 */
@Service
public class GlobalSearch {

    static final int PER_GROUP = 5;
    static final int MIN_LENGTH = 2;

    public enum Kind {
        ORDER, RECEIPT, PRICE_CHANGE, TRIP, CUSTOMER_RETURN, SUPPLIER_RETURN, WRITE_OFF, INVENTORY_COUNT, TRANSFER,
        CUSTOMER_PAYMENT, SUPPLIER_PAYMENT, PRODUCT, CUSTOMER, SUPPLIER, EMPLOYEE
    }

    public record Hit(Kind kind, long id, String title, @Schema(nullable = true) String subtitle, String link) {}

    public record Result(String query, List<Hit> hits) {}

    private final JdbcClient jdbc;

    GlobalSearch(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** V1T-2(a): operator (clients.zoneOnly) — faqat oʻz zonasi mijozlari va oʻzi yaratgan buyurtmalar. Id — son, SQL ga xavfsiz qoʻshiladi. */
    private static String orderZone(Actor actor) {
        return docZone(actor, "o.customer_id", "o.created_by");
    }

    /** Mijoz hujjati (buyurtma, QM) koʻrinishi — roʻyxatdagidek: mijoz operator zonasida yoki hujjatni oʻzi yaratgan. */
    private static String docZone(Actor actor, String customerExpr, String creatorExpr) {
        if (!uz.yuzplus.shared.security.Authorities.has(uz.yuzplus.shared.security.ClientZoneScope.AUTHORITY)) {
            return "";
        }
        return " AND " + uz.yuzplus.shared.security.ClientZoneScope.orderPredicate(customerExpr, creatorExpr)
                .replace(":" + uz.yuzplus.shared.security.ClientZoneScope.PARAM, Long.toString(actor.employeeId()));
    }

    /** Mijoz toʻlovi (MT) koʻrinishi — roʻyxat va kartadagidek: faqat mijoz operator zonasida. */
    private static String customerZone(Actor actor, String customerExpr) {
        if (!uz.yuzplus.shared.security.Authorities.has(uz.yuzplus.shared.security.ClientZoneScope.AUTHORITY)) {
            return "";
        }
        return " AND " + uz.yuzplus.shared.security.ClientZoneScope.predicate(customerExpr)
                .replace(":" + uz.yuzplus.shared.security.ClientZoneScope.PARAM, Long.toString(actor.employeeId()));
    }

    @Transactional(readOnly = true)
    public Result search(Actor actor, Set<String> permissions, String query) {
        String q = query == null ? "" : query.strip();
        if (q.length() < MIN_LENGTH) {
            return new Result(q, List.of());
        }
        String raw = "%" + SearchText.likeEscape(q.toLowerCase(java.util.Locale.ROOT)) + "%";
        List<Hit> hits = new ArrayList<>();
        if (any(permissions, "orders.view", "approvals.view")) {
            hits.addAll(documents(actor, Kind.ORDER, """
                    SELECT o.id, o.number, c.name || COALESCE(' · ' || s.number || ' · ' || s.invoice_number, '') AS sub
                    FROM sales_order o JOIN counterparty c ON c.id = o.customer_id LEFT JOIN sale s ON s.order_id = o.id
                    WHERE o.id = ANY(ARRAY(
                        SELECT id FROM sales_order WHERE lower(number) LIKE :q ESCAPE '\\'
                        UNION SELECT order_id FROM sale WHERE lower(number) LIKE :q ESCAPE '\\' OR lower(invoice_number) LIKE :q ESCAPE '\\'))""" + orderZone(actor),
                    "o", raw, id -> "/orders?open=" + id));
        }
        if (permissions.contains("receipt.view")) {
            hits.addAll(documents(actor, Kind.RECEIPT, """
                    SELECT r.id, r.number, c.name AS sub FROM receipt r JOIN counterparty c ON c.id = r.supplier_id
                    WHERE (lower(r.number) LIKE :q ESCAPE '\\' OR lower(r.invoice_number) LIKE :q ESCAPE '\\')""", "r", raw,
                    id -> "/receipts?open=" + id));
        }
        if (permissions.contains("prices.view")) {
            hits.addAll(documents(actor, Kind.PRICE_CHANGE, """
                    SELECT p.id, p.number, NULL AS sub FROM price_change p WHERE lower(p.number) LIKE :q ESCAPE '\\'""", "p", raw,
                    id -> "/prices?tab=documents&open=" + id));
        }
        if (permissions.contains("shipments.view")) {
            hits.addAll(documents(actor, Kind.TRIP, """
                    SELECT t.id, t.number, d.full_name AS sub FROM trip t JOIN employee d ON d.id = t.driver_id
                    WHERE lower(t.number) LIKE :q ESCAPE '\\'""", "t", raw, id -> "/shipments"));
        }
        if (any(permissions, "qm.view", "qm.create", "qm.approve", "qm.cancelPosted")) {
            hits.addAll(documents(actor, Kind.CUSTOMER_RETURN, """
                    SELECT d.id, d.number, c.name AS sub FROM customer_return d JOIN counterparty c ON c.id = d.customer_id
                    WHERE lower(d.number) LIKE :q ESCAPE '\\'""" + docZone(actor, "d.customer_id", "d.created_by"), "d", raw,
                    id -> "/customer-returns/" + id));
        }
        if (any(permissions, "qy.view", "qy.create", "qy.approve")) {
            hits.addAll(documents(actor, Kind.SUPPLIER_RETURN, """
                    SELECT d.id, d.number, c.name AS sub FROM supplier_return d JOIN counterparty c ON c.id = d.supplier_id
                    WHERE lower(d.number) LIKE :q ESCAPE '\\'""", "d", raw, id -> "/supplier-returns/" + id));
        }
        if (any(permissions, "hc.view", "hc.create", "hc.approve")) {
            hits.addAll(documents(actor, Kind.WRITE_OFF, """
                    SELECT d.id, d.number, w.name AS sub FROM write_off d JOIN warehouse w ON w.id = d.warehouse_id
                    WHERE lower(d.number) LIKE :q ESCAPE '\\'""", "d", raw, id -> "/write-offs/" + id));
        }
        if (any(permissions, "inventory.view", "inventory.create", "inventory.count", "inventory.approve")) {
            hits.addAll(documents(actor, Kind.INVENTORY_COUNT, """
                    SELECT d.id, d.number, w.name AS sub FROM inventory_count d JOIN warehouse w ON w.id = d.warehouse_id
                    WHERE lower(d.number) LIKE :q ESCAPE '\\'""", "d", raw, id -> "/inventory-counts/" + id));
        }
        if (any(permissions, "transfer.view", "transfer.ok", "transfer.send", "transfer.receive")) {
            hits.addAll(documents(actor, Kind.TRANSFER, """
                    SELECT d.id, d.number, wf.name || ' → ' || wt.name AS sub FROM warehouse_transfer d
                    JOIN warehouse wf ON wf.id = d.from_warehouse_id JOIN warehouse wt ON wt.id = d.to_warehouse_id
                    WHERE lower(d.number) LIKE :q ESCAPE '\\'""", "d", raw, id -> "/warehouse-transfers/" + id));
        }
        if (permissions.contains("payments.view")) {
            hits.addAll(documents(actor, Kind.CUSTOMER_PAYMENT, """
                    SELECT d.id, d.number, c.name AS sub FROM customer_payment d JOIN counterparty c ON c.id = d.customer_id
                    WHERE lower(d.number) LIKE :q ESCAPE '\\'""" + customerZone(actor, "d.customer_id"), "d", raw,
                    id -> "/payments/mt/" + id));
            hits.addAll(documents(actor, Kind.SUPPLIER_PAYMENT, """
                    SELECT d.id, d.number, c.name AS sub FROM supplier_payment d JOIN counterparty c ON c.id = d.supplier_id
                    WHERE lower(d.number) LIKE :q ESCAPE '\\'""", "d", raw, id -> "/payments/yt/" + id));
        }
        String[] words = SearchText.normalize(q).split(" ");
        if (permissions.contains("products.view")) {
            hits.addAll(products(q, words));
        }
        boolean customers = permissions.contains("clients.view");
        boolean suppliers = permissions.contains("suppliers.view");
        if (customers || suppliers) {
            hits.addAll(counterparties(q, words, customers, suppliers, permissions, actor.employeeId()));
        }
        if (permissions.contains("staff.view")) {
            hits.addAll(employees(actor, q.toLowerCase(java.util.Locale.ROOT).split("\\s+")));
        }
        return new Result(q, hits);
    }

    private static boolean any(Set<String> permissions, String... keys) {
        for (String k : keys) {
            if (permissions.contains(k)) {
                return true;
            }
        }
        return false;
    }

    private interface Link {
        String of(long id);
    }

    private List<Hit> documents(Actor actor, Kind kind, String sql, String alias, String like, Link link) {
        StringBuilder s = new StringBuilder(sql);
        Map<String, Object> params = new HashMap<>();
        params.put("q", like);
        if (!actor.allBranches()) {
            s.append(" AND ").append(alias).append(".branch_id = :own");
            params.put("own", actor.branchId() == null ? -1L : actor.branchId());
        }
        s.append(" ORDER BY ").append(alias).append(".id DESC LIMIT ").append(PER_GROUP);
        return jdbc.sql(s.toString())
                .params(params)
                .query((rs, n) -> new Hit(kind, rs.getLong("id"), rs.getString("number"), rs.getString("sub"), link.of(rs.getLong("id"))))
                .list();
    }

    /** So'zlarning har biri qidiruv matnida bo'lishi kerak (AND). */
    private static String wordsClause(String column, String[] words, Map<String, Object> params) {
        StringBuilder w = new StringBuilder("true");
        for (int i = 0; i < words.length; i++) {
            w.append(" AND ").append(column).append(" LIKE :w").append(i).append(" ESCAPE '\\'");
            params.put("w" + i, "%" + SearchText.likeEscape(words[i]) + "%");
        }
        return w.toString();
    }

    private List<Hit> products(String q, String[] words) {
        Map<String, Object> params = new HashMap<>();
        params.put("exact", q);
        String sql = "SELECT p.id, p.name, p.code FROM product p WHERE p.active AND (" + wordsClause("p.search_text", words, params)
                + " OR p.code = :exact OR EXISTS (SELECT 1 FROM product_barcode b WHERE b.product_id = p.id AND b.barcode = :exact))"
                + " ORDER BY (p.code = :exact) DESC, p.name LIMIT " + PER_GROUP;
        return jdbc.sql(sql)
                .params(params)
                .query((rs, n) -> new Hit(Kind.PRODUCT, rs.getLong("id"), rs.getString("name"), rs.getString("code"),
                        "/products?q=" + encode(rs.getString("name"))))
                .list();
    }

    /** Ruxsat: mijozlar — clients.view, yetkazib beruvchilar — suppliers.view (P1). */
    private List<Hit> counterparties(String q, String[] words, boolean customers, boolean suppliers, Set<String> permissions,
            long zoneOperatorId) {
        Map<String, Object> params = new HashMap<>();
        params.put("exact", q);
        String scope = customers && suppliers ? "(c.is_customer OR c.is_supplier)" : customers ? "c.is_customer" : "c.is_supplier";
        // OK2: operator (clients.zoneOnly) — mijozlardan faqat oʻz zonalaridagilari; shart faqat zoneOnly ga bogʻliq
        // (faqat suppliers.view boʻlsa ham mijoz-taʼminotchi begona zonadan chiqmaydi — sharhdagidek NOT c.is_customer OR zona)
        if (permissions.contains(uz.yuzplus.shared.security.ClientZoneScope.AUTHORITY)) {
            scope = "(" + scope + ") AND (NOT c.is_customer OR " + uz.yuzplus.shared.security.ClientZoneScope.predicate("c.id") + ")";
            params.put(uz.yuzplus.shared.security.ClientZoneScope.PARAM, zoneOperatorId);
        }
        String sql = "SELECT c.id, c.name, c.tin, c.is_customer FROM counterparty c WHERE " + scope + " AND ("
                + wordsClause("c.search_text", words, params) + " OR c.tin = :exact) ORDER BY (c.tin = :exact) DESC, c.name LIMIT " + PER_GROUP;
        return jdbc.sql(sql)
                .params(params)
                .query((rs, n) -> {
                    boolean customer = customers && rs.getBoolean("is_customer");
                    String name = rs.getString("name");
                    return new Hit(customer ? Kind.CUSTOMER : Kind.SUPPLIER, rs.getLong("id"), name, "STIR " + rs.getString("tin"),
                            (customer ? "/customers?q=" : "/suppliers?q=") + encode(rs.getString("tin")));
                })
                .list();
    }

    private List<Hit> employees(Actor actor, String[] words) {
        Map<String, Object> params = new HashMap<>();
        // Xodimlarda search_text ustuni yo'q — ism va login kichik harfda (kirill so'rov lotin ismni topmaydi; V2 da tarjima bilan).
        StringBuilder w = new StringBuilder("true");
        for (int i = 0; i < words.length; i++) {
            w.append(" AND (lower(e.full_name) LIKE :w").append(i).append(" ESCAPE '\\' OR lower(e.login) LIKE :w").append(i)
                    .append(" ESCAPE '\\')");
            params.put("w" + i, "%" + SearchText.likeEscape(words[i]) + "%");
        }
        if (!actor.allBranches()) {
            w.append(" AND e.branch_id = :own");
            params.put("own", actor.branchId() == null ? -1L : actor.branchId());
        }
        return jdbc.sql("SELECT e.id, e.full_name, e.login FROM employee e WHERE " + w + " ORDER BY e.full_name LIMIT " + PER_GROUP)
                .params(params)
                .query((rs, n) -> new Hit(Kind.EMPLOYEE, rs.getLong("id"), rs.getString("full_name"), rs.getString("login"),
                        "/settings/employees"))
                .list();
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
