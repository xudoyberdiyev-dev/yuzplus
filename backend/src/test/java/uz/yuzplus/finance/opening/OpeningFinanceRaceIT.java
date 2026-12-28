package uz.yuzplus.finance.opening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestTenants;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.finance.PartyLedger;
import uz.yuzplus.finance.PartyLedger.Side;
import uz.yuzplus.finance.opening.OpeningFinanceModels.Kind;
import uz.yuzplus.finance.opening.OpeningFinanceModels.OpeningFinanceLineRequest;
import uz.yuzplus.finance.opening.OpeningFinanceModels.OpeningFinanceRequest;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;

/**
 * Kesish sanasi bugun boʻlgan BQ boshqa hujjatlar bilan bir vaqtda: ikkala tartib. Oqimlar latch va baza qulflari holati bilan
 * boshqariladi — natija tezlikka bogʻliq emas.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class OpeningFinanceRaceIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    OpeningFinances openings;

    @Autowired
    PartyLedger parties;

    @Autowired
    PlatformTransactionManager txManager;

    private ExecutorService pool;
    private CountDownLatch release;

    @BeforeEach
    void start() {
        pool = TestTenants.pool(4);
        release = new CountDownLatch(1);
    }

    @AfterEach
    void stop() throws InterruptedException {
        release.countDown();
        pool.shutdown();
        assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
    }

    // ===== 1-tartib: hujjat avval yozilgan, hali yakunlanmagan =====

    /** Yakunlanmagan hujjat turganda BQ oʻtmaydi (cheksiz kutmaydi — 409), hujjat yakunlangach — davr himoyasi rad etadi. */
    @Test
    void openingNeverSkipsUncommittedDocument() throws Exception {
        for (Side side : Side.values()) {
            CountDownLatch commit = new CountDownLatch(1);
            long b = branch();
            long c = party();
            Actor actor = new Actor(employee("DIRECTOR", b).id(), b, true);
            long bq = debt(actor, b, side, c);
            CountDownLatch written = new CountDownLatch(1);
            Future<?> doc = pool.submit(() -> inTx(() -> {
                write(b, c, side, "250");
                written.countDown();
                await(commit);
            }));
            try {
                await(written);
                assertThat(postCode(bq, actor)).isEqualTo("opening.fin.busy");
                assertThat(ledger(b, c, side, "BQ")).isZero();
            } finally {
                commit.countDown();
            }
            doc.get(30, TimeUnit.SECONDS);
            assertThat(postCode(bq, actor)).isEqualTo("opening.fin.docsBeforeCutoff");
            assertThat(ledger(b, c, side, "BQ")).isZero();
        }
    }

    /**
     * BQ kutayotganda hujjat yakunlandi — BQ uni koʻradi va rad etiladi. Hujjatlar kontragentlarga BQ dagidan teskari tartibda yozadi va
     * kutayotgan BQ boshqa yozuvchini toʻxtatmaydi — deadlock yoʻq.
     */
    @Test
    void waitingOpeningSeesDocumentAndDoesNotDeadlock() throws Exception {
        long b = branch();
        long c1 = party();
        long c2 = party();
        Actor actor = new Actor(employee("DIRECTOR", b).id(), b, true);
        long bq = debt(actor, b, Side.CUSTOMER, c1, c2);
        CountDownLatch written = new CountDownLatch(1);
        Future<?> doc = pool.submit(() -> inTx(() -> {
            write(b, c2, Side.CUSTOMER, "20");
            written.countDown();
            await(release);
            write(b, c1, Side.CUSTOMER, "10");
        }));
        await(written);
        Future<String> opening = pool.submit(() -> postCode(bq, actor));
        until(() -> opening.isDone() || jdbc.sql("SELECT id FROM opening_finance WHERE id = :id FOR UPDATE SKIP LOCKED").param("id", bq)
                .query(Long.class).optional().isEmpty());
        pool.submit(() -> inTx(() -> write(b, c1, Side.CUSTOMER, "5"))).get(30, TimeUnit.SECONDS);
        release.countDown();
        doc.get(30, TimeUnit.SECONDS);
        assertThat(opening.get(30, TimeUnit.SECONDS)).isEqualTo("opening.fin.docsBeforeCutoff");
        assertThat(ledger(b, c1, Side.CUSTOMER, "BQ")).isZero();
        assertThat(ledger(b, c2, Side.CUSTOMER, "BQ")).isZero();
        assertThat(ledger(b, c1, Side.CUSTOMER, "SV")).isEqualByComparingTo("15");
        assertThat(ledger(b, c2, Side.CUSTOMER, "SV")).isEqualByComparingTo("20");
    }

    // ===== 2-tartib: BQ avval tekshirgan, hali yakunlanmagan =====

    /** Hujjat BQ yakunlanishini kutadi, keyin oʻtadi (shu kunning oʻzida ishlash taqiqlanmagan); boshqa filial va tomon kutmaydi. */
    @Test
    void documentWaitsForUncommittedOpening() throws Exception {
        long b = branch();
        long other = branch();
        long c = party();
        Actor actor = new Actor(employee("DIRECTOR", b).id(), b, true);
        long bq = debt(actor, b, Side.CUSTOMER, c);
        Future<?> opening = holdOpening(bq, actor);

        Future<?> doc = pool.submit(() -> inTx(() -> write(b, c, Side.CUSTOMER, "250")));
        until(() -> doc.isDone() || waitsForOpening(b, Side.CUSTOMER));
        assertThat(doc.isDone()).as("hujjat BQ yakunlanishidan oldin yozilmaydi").isFalse();
        pool.submit(() -> inTx(() -> {
            write(other, c, Side.CUSTOMER, "1");
            write(b, c, Side.SUPPLIER, "2");
        })).get(30, TimeUnit.SECONDS);
        assertThat(doc.isDone()).isFalse();

        release.countDown();
        opening.get(30, TimeUnit.SECONDS);
        doc.get(30, TimeUnit.SECONDS);
        assertThat(ledger(b, c, Side.CUSTOMER, "BQ")).isEqualByComparingTo("1000");
        assertThat(ledger(b, c, Side.CUSTOMER, "SV")).isEqualByComparingTo("250");
        assertThat(parties.openDocs(b, c, Side.CUSTOMER)).extracting(PartyLedger.OpenDoc::type).containsExactly("BQ", "SV");
    }

    /** Toʻlov (MT) BQ ni kutadi va uning qarzini koʻradi: summa avansga emas, BQ ga taqsimlanadi. */
    @Test
    void paymentWaitsAndIsAllocatedToOpening() throws Exception {
        long b = branch();
        long c = party();
        Actor actor = new Actor(employee("DIRECTOR", b).id(), b, true);
        long bq = debt(actor, b, Side.CUSTOMER, c);
        Cookie cashier = login(employee("CASHIER", b).login());
        MvcResult draft = send("/api/payments/customer", cashier, "{\"branchId\":" + b + ",\"customerId\":" + c + ",\"accountId\":"
                + account(b, "CASH") + ",\"amount\":\"400\"}");
        assertThat(draft.getResponse().getStatus()).isEqualTo(201);
        long mt = ((Number) JsonPath.read(draft.getResponse().getContentAsString(), "$.id")).longValue();
        Future<?> opening = holdOpening(bq, actor);

        Future<MvcResult> payment = pool.submit(() -> send("/api/payments/customer/" + mt + "/post", cashier, "{}"));
        until(() -> payment.isDone() || waitsForOpening(b, Side.CUSTOMER));
        assertThat(payment.isDone()).isFalse();
        release.countDown();
        opening.get(30, TimeUnit.SECONDS);
        MvcResult done = payment.get(30, TimeUnit.SECONDS);
        assertThat(done.getResponse().getStatus()).isEqualTo(200);
        String json = done.getResponse().getContentAsString();
        assertThat((String) JsonPath.read(json, "$.advance")).isEqualTo("0.00");
        assertThat((String) JsonPath.read(json, "$.allocations[0].docNumber")).startsWith("BQ-");
        assertThat(parties.balance(b, c, Side.CUSTOMER).amount()).isEqualByComparingTo("600");
    }

    // ===== Kassa BQ =====

    /** Hisoblar hujjatdagi tartibda emas, id tartibida qulflanadi (hisoblararo koʻchirish bilan bir xil) — deadlock yoʻq. */
    @Test
    void moneyOpeningLocksAccountsInIdOrder() throws Exception {
        long b = branch();
        long low = account(b, "CASH");
        long high = account(b, "BANK");
        assertThat(low).isLessThan(high);
        Actor actor = new Actor(employee("DIRECTOR", b).id(), b, true);
        long bq = openings.create(new OpeningFinanceRequest(Kind.MONEY, b, today(), null, List.of(
                new OpeningFinanceLineRequest(null, high, "200", null, null), new OpeningFinanceLineRequest(null, low, "100", null, null))), actor);
        Future<String> opening = new TransactionTemplate(txManager).execute(st -> {
            jdbc.sql("SELECT id FROM money_account WHERE id = :a FOR UPDATE").param("a", low).query(Long.class).single();
            Future<String> f = pool.submit(() -> postCode(bq, actor));
            until(() -> f.isDone() || jdbc.sql("SELECT EXISTS (SELECT 1 FROM pg_locks l WHERE NOT l.granted AND pg_backend_pid() = ANY(pg_blocking_pids(l.pid)))")
                    .query(Boolean.class).single());
            assertThat(f.isDone()).isFalse();
            // BQ past id dagi hisobni kutyapti — yuqorisini hali olmagan
            jdbc.sql("SELECT id FROM money_account WHERE id = :a FOR UPDATE NOWAIT").param("a", high).query(Long.class).single();
            return f;
        });
        assertThat(opening.get(30, TimeUnit.SECONDS)).isEqualTo("OK");
        assertThat(jdbc.sql("SELECT sum(balance) FROM money_account WHERE id IN (:a, :b)").param("a", low).param("b", high)
                .query(BigDecimal.class).single()).isEqualByComparingTo("300");
    }

    /** Qulf faqat chaqiruvchi hujjat tranzaksiyasida maʼnoga ega — tranzaksiyasiz chaqirib boʻlmaydi. */
    @Test
    void locksRequireTransaction() {
        assertThatThrownBy(() -> parties.lockForOpening(1L, Side.CUSTOMER))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
        assertThatThrownBy(() -> parties.lockParty(1L, 1L, Side.CUSTOMER))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
    }

    // ===== Yordamchi =====

    /** BQ oʻtkazilgan, lekin tranzaksiyasi {@code release} gacha ochiq. */
    private Future<?> holdOpening(long bq, Actor actor) {
        CountDownLatch posted = new CountDownLatch(1);
        Future<?> f = pool.submit(() -> inTx(() -> {
            openings.post(bq, actor);
            posted.countDown();
            await(release);
        }));
        await(posted);
        return f;
    }

    private String postCode(long bq, Actor actor) {
        try {
            openings.post(bq, actor);
            return "OK";
        } catch (YuzplusException e) {
            return e.code();
        }
    }

    private long debt(Actor actor, long branch, Side side, long... counterparties) {
        List<OpeningFinanceLineRequest> lines = java.util.Arrays.stream(counterparties)
                .mapToObj(c -> new OpeningFinanceLineRequest(c, null, "1000", null, null)).toList();
        return openings.create(new OpeningFinanceRequest(side == Side.CUSTOMER ? Kind.CUSTOMER_DEBT : Kind.SUPPLIER_DEBT, branch, today(), null, lines),
                actor);
    }

    private void write(long branch, long party, Side side, String amount) {
        long id = ThreadLocalRandom.current().nextLong(1, 1_000_000_000L);
        parties.record(new PartyLedger.DocRef("SV", id, "SV-SINOV-" + id), branch, party, side, Money.of(amount), null, null);
    }

    private void inTx(Runnable work) {
        new TransactionTemplate(txManager).executeWithoutResult(st -> work.run());
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(30, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void until(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("holat 30 s da yuz bermadi").isLessThan(deadline);
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    /** Kimdir shu filial va tomon jurnali qulfini kutyapti. */
    private boolean waitsForOpening(long branch, Side side) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM pg_locks WHERE locktype = 'advisory' AND NOT granted
                  AND ((CAST(classid AS BIGINT) << 32) | CAST(objid AS BIGINT))
                      = (hashtextextended('party-space:' || :s || ':' || :b, 0) # yuzplus_lock_salt()))""")
                .param("s", side.name())
                .param("b", branch)
                .query(Boolean.class)
                .single();
    }

    private BigDecimal ledger(long branch, long party, Side side, String docType) {
        return jdbc.sql("""
                SELECT coalesce(sum(amount), 0) FROM party_ledger WHERE branch_id = :b AND counterparty_id = :c AND side = :s AND doc_type = :t""")
                .param("b", branch)
                .param("c", party)
                .param("s", side.name())
                .param("t", docType)
                .query(BigDecimal.class)
                .single();
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Tashkent"));
    }

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = Stream.generate(() -> String.valueOf((char) ('A' + rnd.nextInt(26)))).limit(3).reduce("", String::concat);
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Poyga sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private long party() {
        return jdbc.sql("INSERT INTO counterparty (tin, name, is_customer, is_supplier) VALUES (:t, :n, true, true) RETURNING id")
                .param("t", String.valueOf(500_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L)))
                .param("n", "Kontragent " + UUID.randomUUID().toString().substring(0, 6))
                .query(Long.class)
                .single();
    }

    private long account(long branch, String kind) {
        String code = "BP" + UUID.randomUUID().toString().substring(0, 8);
        return jdbc.sql("INSERT INTO money_account (branch_id, kind, code, name, account_no) VALUES (:b, :k, :c, :n, :no) RETURNING id")
                .param("b", branch)
                .param("k", kind)
                .param("c", code)
                .param("n", "Hisob " + code)
                .param("no", kind.equals("BANK") ? "2020800" + code.substring(2) : null)
                .query(Long.class)
                .single();
    }

    private record Employee(long id, String login) {}

    private Employee employee(String role, long branchId) {
        String login = "bp" + UUID.randomUUID().toString().substring(0, 8);
        return new Employee(jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :role, id, :b, :hash, false FROM role WHERE code = :role RETURNING id""")
                .param("login", login)
                .param("b", branchId)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .query(Long.class)
                .single(), login);
    }

    private Cookie login(String login) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}")).andReturn();
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("sessiya yoʻq");
    }

    private MvcResult send(String url, Cookie session, String body) throws Exception {
        return mvc.perform(post(url).with(csrf()).cookie(session).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
    }
}
