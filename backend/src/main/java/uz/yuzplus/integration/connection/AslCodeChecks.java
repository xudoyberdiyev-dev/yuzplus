package uz.yuzplus.integration.connection;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import uz.yuzplus.integration.connection.AslBelgisiClient.CodeInfo;
import uz.yuzplus.integration.connection.AslBelgisiClient.ProviderException;
import uz.yuzplus.integration.connection.CodeCheckModels.CodeCheckView;
import uz.yuzplus.integration.connection.CodeCheckModels.CodeProblem;
import uz.yuzplus.integration.connection.CodeCheckModels.StoredItem;
import uz.yuzplus.integration.connection.CodeVerdicts.Issue;
import uz.yuzplus.integration.connection.IntegrationConnections.UsableKey;
import uz.yuzplus.sales.MarkingCodeGate;
import uz.yuzplus.sales.OrderMarkCodes;
import uz.yuzplus.sales.OrderMarkCodes.MarkedCode;
import uz.yuzplus.sales.OrderMarkCodes.OrderCodes;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.text.Texts;

/**
 * INT-1: buyurtma markirovka kodlarini Asl Belgisida tekshirish (faqat oʻqish).
 *
 * <p>Kodlar 1 000 tadan toʻplanadi, soʻrovlar {@link RequestPacer} bilan (standart 10 / soniya). Tashqi soʻrov tranzaksiyadan
 * tashqarida. Xizmat ishlamasa (tarmoq, timeout, 5xx, 429) — qolgan kodlar «tekshirib boʻlmadi», natija saqlanadi va buyurtma
 * toʻxtamaydi. Standart — ogohlantirish rejimi; qatʼiy rejimda ({@link MarkingCodeGate}) faqat aniq muammo toʻxtatadi.
 * Kalit logga, javobga va auditga tushmaydi.
 */
@Service
class AslCodeChecks implements MarkingCodeGate {

    private static final Logger log = LoggerFactory.getLogger(AslCodeChecks.class);

    /** Bitta tekshiruvda koʻpi bilan (20 soʻrov). */
    static final int MAX_CODES = 20_000;
    /** Saqlanadigan va qaytariladigan muammoli kodlar soni. */
    static final int MAX_ITEMS = 2_000;
    /** Bitta tekshiruvning umumiy muddati (sekin xizmatda soʻrov cheksiz choʻzilmasin; navbat kutishi ham shu ichida). */
    private final Duration maxTotal;

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final AuditLog audit;
    private final IntegrationConnections connections;
    private final AslBelgisiClient client;
    private final OrderMarkCodes orderCodes;
    private final Features features;
    private final Texts texts;
    private final JsonMapper json;
    private final Clock clock;
    private final RequestPacer pacer;
    private final CheckThrottle throttle;

    AslCodeChecks(JdbcClient jdbc, TransactionTemplate tx, AuditLog audit, IntegrationConnections connections, AslBelgisiClient client,
            OrderMarkCodes orderCodes, Features features, Texts texts, JsonMapper json, Clock clock,
            @Value("${yuzplus.integration.asl-belgisi.requests-per-second:10}") int perSecond,
            @Value("${yuzplus.integration.codes-check-interval-seconds:10}") long intervalSeconds,
            @Value("${yuzplus.integration.codes-check-total-seconds:60}") long totalSeconds) {
        this.maxTotal = Duration.ofSeconds(totalSeconds);
        this.jdbc = jdbc;
        this.tx = tx;
        this.audit = audit;
        this.connections = connections;
        this.client = client;
        this.orderCodes = orderCodes;
        this.features = features;
        this.texts = texts;
        this.json = json;
        this.clock = clock;
        this.pacer = new RequestPacer(perSecond, RequestPacer.SYSTEM);
        this.throttle = new CheckThrottle(Duration.ofSeconds(intervalSeconds));
    }

    // --- tekshirish ---

    /**
     * Tezlik navbati kaliti. Har kompaniya oʻz sxemasida, {@code integration_connection.id} IDENTITY — shuning uchun kompaniya
     * ham kalitga kiradi (aks holda turli kompaniyalarning 1-ulanishi bitta navbatga tushadi).
     */
    static String lane(long companyId, long connectionId) {
        return companyId + ":connection:" + connectionId;
    }

    CodeCheckView check(Actor actor, long orderId) {
        OrderCodes order = orderCodes.active(actor, orderId).orElseThrow(() -> YuzplusException.notFound("integration.codes.orderNotFound"));
        List<MarkedCode> codes = order.codes();
        if (codes.isEmpty()) {
            throw YuzplusException.conflict("integration.codes.none");
        }
        if (codes.size() > MAX_CODES) {
            throw YuzplusException.badRequest("integration.codes.tooMany", String.valueOf(MAX_CODES));
        }
        String throttleKey = TenantContext.effective().companyId() + ":" + orderId;
        if (!throttle.tryAcquire(throttleKey, clock.instant())) {
            long seconds = throttle.retryAfter(throttleKey, clock.instant()).map(d -> Math.max(1, (d.toMillis() + 999) / 1000)).orElse(1L);
            throw new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "integration.codes.checkTooOften", String.valueOf(seconds));
        }

        // buyurtma ichida takror (bir kod ikki marta)
        Map<String, Integer> seen = new HashMap<>();
        codes.forEach(c -> seen.merge(c.code(), 1, Integer::sum));
        List<String> unique = new ArrayList<>(new LinkedHashSet<>(codes.stream().map(MarkedCode::code).toList()));

        Map<String, List<CodeInfo>> answers = new HashMap<>();
        Set<String> asked = new LinkedHashSet<>();
        String serviceError = null;
        String branchTin = "";
        try {
            UsableKey key = connections.usableKey(order.branchId());
            branchTin = key.branchTin();
            // tezlik kalit (kompaniya + ulanish) boʻyicha; umumiy muddat navbat kutishini ham oʻz ichiga oladi
            String lane = lane(TenantContext.effective().companyId(), key.connectionId());
            long deadline = pacer.nanos() + maxTotal.toNanos();
            for (int from = 0; from < unique.size(); from += AslBelgisiClient.MAX_CODES_PER_REQUEST) {
                if (from > 0 && pacer.nanos() - deadline > 0) {
                    // umumiy muddat tugadi — qolganlari «tekshirib boʻlmadi», foydalanuvchi kutib qolmaydi
                    throw new ProviderException("integration.providerTimeout", null);
                }
                List<String> batch = unique.subList(from, Math.min(unique.size(), from + AslBelgisiClient.MAX_CODES_PER_REQUEST));
                try {
                    if (!pacer.acquire(lane, deadline)) {
                        // muddatgacha navbatda joy yoʻq (boshqa tekshiruvlar band qilgan) — qolganlari «tekshirib boʻlmadi»
                        throw new ProviderException("integration.providerLimit", null);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new ProviderException("integration.providerUnavailable", null);
                }
                List<CodeInfo> infos;
                try {
                    infos = client.codes(key.key(), batch);
                } catch (ProviderException e) {
                    if (e.keyRejected()) {
                        // kalit rad etildi — ulanish «Xato» ga oʻtadi (INT-0 tekshiruvi kabi), keyingi soʻrovlar yuborilmaydi
                        try {
                            connections.markKeyRejected(actor, key, e.code());
                        } catch (RuntimeException dbError) {
                            // holatni yozib boʻlmadi — 500 emas, natija «tekshirib boʻlmadi»; logda kalit yoʻq
                            log.warn("Asl Belgisi: ulanish holatini yozib boʻlmadi: buyurtma {}, {}", orderId, dbError.getClass().getName());
                        }
                        throw e;
                    }
                    if (e.httpStatus() == 400) {
                        // shu toʻplam qabul qilinmadi (masalan notoʻgʻri kod formati) — faqat uning kodlari «tekshirib boʻlmadi»
                        asked.addAll(batch);
                        if (serviceError == null) {
                            serviceError = "integration.codes.batchRejected";
                        }
                        continue;
                    }
                    throw e;
                } catch (RuntimeException e) {
                    // kutilmagan xato — 500 emas, «tekshirib boʻlmadi»; logda faqat turi, kalit yoʻq
                    log.warn("Asl Belgisi kod tekshiruvida kutilmagan xato: buyurtma {}, {}", orderId, e.getClass().getName());
                    throw new ProviderException("integration.providerError", null);
                }
                asked.addAll(batch);
                Set<String> inBatch = Set.copyOf(batch);
                for (CodeInfo i : infos) {
                    if (inBatch.contains(i.code())) {
                        answers.computeIfAbsent(i.code(), k -> new ArrayList<>()).add(i);
                    }
                }
            }
        } catch (ProviderException e) {
            serviceError = e.code();
        }

        List<StoredItem> items = new ArrayList<>();
        int ok = 0;
        int problems = 0;
        int unverified = 0;
        for (MarkedCode c : codes) {
            boolean duplicate = seen.get(c.code()) > 1;
            List<CodeInfo> a = answers.getOrDefault(c.code(), List.of());
            // bir kodga bir nechta javob — noaniq: «tekshirib boʻlmadi»
            Optional<CodeInfo> info = a.size() == 1 ? Optional.of(a.get(0)) : Optional.empty();
            boolean aggregate = c.kind() == OrderMarkCodes.Kind.AGGREGATE;
            Issue issue = CodeVerdicts.classify(info, branchTin, CodeVerdicts.expectedGtins(c.productGtins(), c.gtin()), aggregate, duplicate);
            if (issue == Issue.OK) {
                ok++;
                continue;
            }
            if (issue.problem()) {
                problems++;
            } else {
                unverified++;
            }
            // xizmat butunlay ishlamagan kodlar roʻyxatga yozilmaydi (faqat soni) — roʻyxat foydasiz uzun boʻlmasin
            boolean serviceDown = issue == Issue.UNVERIFIED && !asked.contains(c.code());
            if (!serviceDown) {
                String status = issue == Issue.BAD_STATUS ? info.flatMap(CodeInfo::status).map(CodeVerdicts::safeStatus).orElse(null) : null;
                items.add(new StoredItem(c.markId(), c.code(), c.productName(), issue, status));
            }
        }
        // muammolilar roʻyxat boshida
        items.sort((x, y) -> Boolean.compare(!x.issue().problem(), !y.issue().problem()));
        // MAX_ITEMS + 1 tagacha saqlanadi: ortiqcha bittasi faqat «roʻyxat qisqartirilgan» belgisi (koʻrsatilmaydi)
        List<StoredItem> kept = items.size() > MAX_ITEMS + 1 ? List.copyOf(items.subList(0, MAX_ITEMS + 1)) : items;
        int total = codes.size();
        int finalOk = ok;
        int finalProblems = problems;
        int finalUnverified = unverified;
        String finalError = serviceError;
        String fingerprint = fingerprint(codes.stream().map(MarkedCode::markId).toList());
        Long id = tx.execute(s -> {
            Long newId = jdbc.sql("""
                    INSERT INTO integration_code_check (order_id, branch_id, checked_by, total, ok, problems, unverified, fingerprint, service_error, items)
                    VALUES (:o, :b, :e, :t, :ok, :p, :u, :f, :err, CAST(:items AS jsonb)) RETURNING id""")
                    .param("o", orderId)
                    .param("b", order.branchId())
                    .param("e", actor.employeeId())
                    .param("t", total)
                    .param("ok", finalOk)
                    .param("p", finalProblems)
                    .param("u", finalUnverified)
                    .param("f", fingerprint)
                    .param("err", finalError)
                    .param("items", json.writeValueAsString(kept))
                    .query(Long.class)
                    .single();
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("total", total);
            after.put("problems", finalProblems);
            after.put("unverified", finalUnverified);
            if (finalError != null) {
                after.put("serviceError", finalError);
            }
            audit.record(AuditEntry.of("integration.codesCheck", "sales_order", orderId).change(null, after), actor);
            return newId;
        });
        log.info("Asl Belgisi kod tekshiruvi: buyurtma {}, jami {}, muammo {}, tekshirilmadi {}{}", orderId, total, problems, unverified,
                serviceError == null ? "" : " (" + serviceError + ")");
        return view(load(id).orElseThrow(), order, true);
    }

    /** Oxirgi tekshiruv (boʻlmasa — boʻsh) va filialda qatʼiy rejim yoqilganmi. */
    Latest latest(Actor actor, long orderId) {
        OrderCodes order = orderCodes.active(actor, orderId).orElseThrow(() -> YuzplusException.notFound("integration.codes.orderNotFound"));
        Optional<CodeCheckView> last = latestRow(orderId).map(r -> view(r, order, false));
        boolean strict = last.map(CodeCheckView::strict).orElseGet(() -> connections.strictActive(order.branchId()));
        return new Latest(last, strict);
    }

    record Latest(Optional<CodeCheckView> last, boolean strict) {}

    // --- qatʼiy rejim (sales → yakunlash) ---

    @Override
    public Optional<YuzplusException> blockFinish(long orderId, long branchId) {
        if (!features.isOn(Feature.NEW_FEATURES) || !connections.strictActive(branchId)) {
            return Optional.empty();
        }
        List<Long> active = orderCodes.activeMarkIds(orderId);
        if (active.size() > MAX_CODES) {
            // bunday buyurtmani bitta tekshiruvda tekshirib boʻlmaydi — qatʼiy rejim uni abadiy toʻxtatmasin («tekshirib boʻlmadi»)
            log.info("Qatʼiy rejim: buyurtma {} da {} ta kod (> {}) — tekshiruvsiz oʻtkazildi", orderId, active.size(), MAX_CODES);
            return Optional.empty();
        }
        Optional<Stored> last = latestRow(orderId);
        if (last.isEmpty() || !last.get().fingerprint().equals(fingerprint(active))) {
            return Optional.of(YuzplusException.conflict("integration.codes.checkRequired"));
        }
        if (last.get().problems() > 0) {
            return Optional.of(YuzplusException.conflict("integration.codes.blocked", String.valueOf(last.get().problems())));
        }
        return Optional.empty();
    }

    // --- ichki ---

    private record Stored(long id, Instant checkedAt, String checkedBy, int total, int ok, int problems, int unverified, String fingerprint,
            String serviceError, String items) {}

    private Optional<Stored> latestRow(long orderId) {
        return query("c.order_id = :v", orderId);
    }

    private Optional<Stored> load(long id) {
        return query("c.id = :v", id);
    }

    private Optional<Stored> query(String where, long v) {
        return jdbc.sql("""
                SELECT c.id, c.checked_at, e.full_name, c.total, c.ok, c.problems, c.unverified, c.fingerprint, c.service_error, c.items::text AS items
                FROM integration_code_check c LEFT JOIN employee e ON e.id = c.checked_by
                """ + "WHERE " + where + " ORDER BY c.id DESC LIMIT 1")
                .param("v", v)
                .query((rs, n) -> new Stored(rs.getLong("id"), instant(rs.getTimestamp("checked_at")), rs.getString("full_name"), rs.getInt("total"),
                        rs.getInt("ok"), rs.getInt("problems"), rs.getInt("unverified"), rs.getString("fingerprint"), rs.getString("service_error"),
                        rs.getString("items")))
                .optional();
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private CodeCheckView view(Stored r, OrderCodes order, boolean fresh) {
        List<StoredItem> stored = json.readValue(r.items() == null ? "[]" : r.items(), new TypeReference<List<StoredItem>>() {});
        boolean truncated = stored.size() > MAX_ITEMS;
        List<CodeProblem> items = stored.stream().limit(MAX_ITEMS).map(i -> new CodeProblem(i.markId(), i.code(), i.product(), i.issue(), i.status(),
                texts.get("integration.codes.issue." + i.issue().name(), i.status() == null ? "" : i.status()),
                texts.get("integration.codes.action." + i.issue().name()))).collect(Collectors.toList());
        boolean stale = !fresh && !r.fingerprint().equals(fingerprint(order.codes().stream().map(MarkedCode::markId).toList()));
        String error = r.serviceError() == null ? null : texts.find(r.serviceError()).orElse(texts.get("integration.providerError"));
        return new CodeCheckView(order.orderId(), order.number(), r.checkedAt(), r.checkedBy(), r.total(), r.ok(), r.problems(), r.unverified(),
                stale, connections.strictActive(order.branchId()), r.serviceError(), error, summary(r), items, truncated);
    }

    private String summary(Stored r) {
        if (r.problems() > 0 && r.unverified() > 0) {
            return texts.get("integration.codes.summaryMixed", String.valueOf(r.problems()), String.valueOf(r.unverified()));
        }
        if (r.problems() > 0) {
            return texts.get("integration.codes.summaryProblems", String.valueOf(r.problems()));
        }
        if (r.unverified() > 0) {
            return texts.get("integration.codes.summaryUnverified", String.valueOf(r.unverified()));
        }
        return texts.get("integration.codes.summaryOk", String.valueOf(r.total()));
    }

    /** Kodlar toʻplamining izi: tartiblangan id’lar SHA-256 (hex, 64 belgi). */
    static String fingerprint(List<Long> markIds) {
        String joined = markIds.stream().sorted().map(String::valueOf).collect(Collectors.joining(","));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(joined.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
