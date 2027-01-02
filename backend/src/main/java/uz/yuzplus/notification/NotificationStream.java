package uz.yuzplus.notification;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.EmployeeSessionsEnded;
import uz.yuzplus.shared.security.LiveSessionCheck;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * Bildirishnomalar real vaqtda (SPEC 10 — Server-Sent Events). Har xodimning ochiq oynalari (bir nechta varaq bo'lishi
 * mumkin) shu yerda saqlanadi. Hodisada faqat «o'zgardi» signali ketadi — ma'lumotning o'zi oddiy GET orqali olinadi
 * (ruxsat va filial filtri bitta joyda qoladi). Bitta server nusxasi uchun; bir nechta nusxada — so'rov oralig'i zaxira.
 */
@Component
class NotificationStream {

    static final String EVENT_CHANGED = "notifications";
    private static final long TIMEOUT_MS = Duration.ofMinutes(30).toMillis();
    private static final Logger log = LoggerFactory.getLogger(NotificationStream.class);

    /** SA0-1 (7a-4): kalit — kompaniya + xodim (xodim id lari kompaniyalar orasida takrorlanadi). */
    record Key(long companyId, long employeeId) {}

    private final Map<Key, Set<SseEmitter>> emitters = new ConcurrentHashMap<>();
    /** Har ulanishning filial doirasi — mavzu signallari faqat shu filialni ko'radiganlarga. */
    private final Map<SseEmitter, Actor> scopes = new ConcurrentHashMap<>();
    /** XV-11: bitta xodimga ochiq ulanishlar chegarasi — oshsa, eng eskisi yopiladi (resurs tugashidan himoya). */
    static final int MAX_PER_EMPLOYEE = 5;
    private final AtomicLong sequence = new AtomicLong();
    private final Map<SseEmitter, Long> opened = new ConcurrentHashMap<>();
    /** Yuborish alohida oqimda: uzilgan ulanish hujjat o'tkazayotgan so'rovni hech qachon to'xtatmasin va xato qaytarmasin. */
    private final ExecutorService sender = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "notification-sse");
        t.setDaemon(true);
        return t;
    });

    /** SA6-5: texnik ishlar yoqilsa ochiq ulanishlar yopiladi (qayta ulanish kirish filtrida 503 oladi). */
    private volatile uz.yuzplus.shared.maintenance.MaintenanceStatus maintenance;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setMaintenance(uz.yuzplus.shared.maintenance.MaintenanceStatus maintenance) {
        this.maintenance = maintenance;
    }

    /** Ochiq oqim seansi/doirasi davriy tekshiruvi (identity modulidagi amalga oshirish, shared interfeys orqali). */
    private volatile LiveSessionCheck sessionCheck;
    /** Har ulanishning obuna paytidagi seans/token va doira izi. */
    private final Map<SseEmitter, LiveSessionCheck.Ticket> tickets = new ConcurrentHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSessionCheck(LiveSessionCheck sessionCheck) {
        this.sessionCheck = sessionCheck;
    }

    @PreDestroy
    void shutdown() {
        sender.shutdownNow();
    }

    SseEmitter subscribe(Actor actor) {
        return subscribe(actor, null);
    }

    /**
     * @param ticket obuna qilgan seans/token va doira izi — davriy tekshiruvda ({@link #verifySessions}) seans yoʻqolsa yoki doira
     *     oʻzgarsa ulanish yopiladi; {@code null} — tekshirilmaydi (faqat hodisa bilan yopiladi)
     */
    SseEmitter subscribe(Actor actor, LiveSessionCheck.Ticket ticket) {
        Key employeeId = new Key(TenantContext.effective().companyId(), actor.employeeId());
        SseEmitter emitter = new SseEmitter(TIMEOUT_MS);
        scopes.put(emitter, actor);
        if (ticket != null) {
            tickets.put(emitter, ticket);
        }
        opened.put(emitter, sequence.incrementAndGet());
        emitters.computeIfAbsent(employeeId, k -> ConcurrentHashMap.newKeySet()).add(emitter);
        evictOldest(employeeId);
        emitter.onCompletion(() -> remove(employeeId, emitter));
        emitter.onTimeout(() -> remove(employeeId, emitter));
        emitter.onError(e -> remove(employeeId, emitter));
        send(employeeId, emitter, SseEmitter.event().name("ready").data("ok").reconnectTime(5_000));
        return emitter;
    }

    /** Xodimlarning ochiq oynalariga «bildirishnomalar o'zgardi» signali. */
    void changed(Collection<Long> employeeIds) {
        signal(employeeIds, EVENT_CHANGED);
    }

    /** Xodimlarning ochiq oynalariga berilgan nomdagi signal (masalan «messages» — yangi xabar yoki o'qildi belgisi). */
    void signal(Collection<Long> employeeIds, String event) {
        long company = TenantContext.effective().companyId();
        Set<Key> ids = employeeIds.stream().map(id -> new Key(company, id)).collect(java.util.stream.Collectors.toUnmodifiableSet());
        try {
            sender.execute(() -> {
                for (Key id : ids) {
                    for (SseEmitter e : emitters.getOrDefault(id, Set.of())) {
                        send(id, e, SseEmitter.event().name(event).data("changed"));
                    }
                }
            });
        } catch (RuntimeException ex) {
            log.debug("SSE signal yuborilmadi", ex);
        }
    }

    /**
     * Mavzu signali (masalan «orders» — buyurtma holati o'zgardi) shu filialni ko'radigan barcha ochiq oynalarga.
     * Ma'lumot yuborilmaydi — sahifa o'z so'rovi (ruxsat va filial filtri bilan) orqali yangilanadi.
     */
    void broadcast(String topic, long branchId) {
        broadcast(TenantContext.effective().companyId(), topic, branchId);
    }

    /** SA0-1: faqat shu kompaniyaning ochiq oynalariga (filial id lari kompaniyalar orasida takrorlanadi). */
    void broadcast(long companyId, String topic, long branchId) {
        if (!topic.matches("[a-z]{1,32}")) {
            return;
        }
        try {
            sender.execute(() -> emitters.forEach((id, set) -> set.forEach(e -> {
                Actor a = scopes.get(e);
                if (id.companyId() == companyId && a != null && a.canAccessBranch(branchId)) {
                    send(id, e, SseEmitter.event().name(topic).data(Long.toString(branchId)));
                }
            })));
        } catch (RuntimeException ex) {
            log.debug("SSE mavzu signali yuborilmadi", ex);
        }
    }

    /** Signal faqat joriy tranzaksiya muvaffaqiyatli yakunlangach (bekor qilinsa — signal yo'q); tranzaksiyasiz — darhol. */
    void changedAfterCommit(Collection<Long> employeeIds) {
        signalAfterCommit(employeeIds, EVENT_CHANGED);
    }

    /** {@link #signal} — joriy tranzaksiya muvaffaqiyatli yakunlangach. */
    void signalAfterCommit(Collection<Long> employeeIds, String event) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            signal(employeeIds, event);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                signal(employeeIds, event);
            }
        });
    }

    /** Proksi va brauzer ulanishni uzib qo'ymasligi uchun; uzilgan ulanishlar shu yerda tozalanadi. */
    @Scheduled(fixedDelay = 25_000, initialDelay = 25_000)
    void heartbeat() {
        uz.yuzplus.shared.maintenance.MaintenanceStatus m = maintenance;
        if (m != null && m.maintenanceActive()) {
            closeAll();
            return;
        }
        // avval ping (navbatga qoʻyiladi), keyin seans tekshiruvi — baza sekinlashsa ham ping kechikmaydi
        try {
            sender.execute(() -> emitters.forEach((id, set) -> set.forEach(e -> send(id, e, SseEmitter.event().comment("ping")))));
        } catch (RuntimeException ex) {
            log.debug("SSE ping yuborilmadi", ex);
        }
        verifySessions();
    }

    /**
     * Ochiq ulanishlarning seansi/tokeni hali bormi va xodim doirasi oʻzgarmaganmi — bitta partiyali tekshiruv. Xodimning oʻzi
     * boshlagan yoʻllar (oʻz parolini/loginini almashtirish, «boshqalarini tugatish»), rol doirasi/holati oʻzgarishi, boshqa
     * kompaniyalardagi seanslarni oʻchirish va kompaniyani toʻxtatish hodisa yubormasa ham — keyingi heartbeat’da yopiladi.
     */
    void verifySessions() {
        LiveSessionCheck check = sessionCheck;
        if (check == null || tickets.isEmpty()) {
            return;
        }
        Set<LiveSessionCheck.Ticket> stale = check.stale(Set.copyOf(tickets.values()));
        if (stale.isEmpty()) {
            return;
        }
        emitters.forEach((id, set) -> List.copyOf(set).forEach(e -> {
            LiveSessionCheck.Ticket t = tickets.get(e);
            if (t != null && stale.contains(t)) {
                remove(id, e);
                try {
                    e.complete();
                } catch (Exception ignored) {
                    // allaqachon yopilgan
                }
            }
        }));
    }

    /** Barcha ochiq ulanishlarni yopish (texnik ishlar). */
    void closeAll() {
        emitters.forEach((id, set) -> List.copyOf(set).forEach(e -> {
            remove(id, e);
            try {
                e.complete();
            } catch (Exception ignored) {
                // allaqachon yopilgan
            }
        }));
    }

    /**
     * Xodimning seanslari tugatilgach (bloklash, doira oʻzgarishi va h.k.) uning shu kompaniyadagi ochiq oynalari yopiladi:
     * obuna paytidagi eski filial doirasi bilan signal olish davom etmasin. Tranzaksiya yakunlangach — oldinroq yopilsa,
     * brauzer hali oʻchirilmagan seans bilan eski doirada qayta ulanib olishi mumkin.
     */
    @TransactionalEventListener(fallbackExecution = true)
    void onSessionsEnded(EmployeeSessionsEnded e) {
        close(new Key(e.companyId(), e.employeeId()));
    }

    /** Bitta xodimning (shu kompaniyadagi) barcha ochiq ulanishlarini yopish. */
    void close(Key employeeId) {
        for (SseEmitter e : List.copyOf(emitters.getOrDefault(employeeId, Set.of()))) {
            remove(employeeId, e);
            try {
                e.complete();
            } catch (Exception ignored) {
                // allaqachon yopilgan
            }
        }
    }

    /** Testlar uchun: navbatdagi barcha yuborishlar tugashini kutadi. */
    void awaitSent() throws Exception {
        sender.submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    int subscribers(long employeeId) {
        return emitters.getOrDefault(new Key(TenantContext.effective().companyId(), employeeId), Set.of()).size();
    }

    private void send(Key employeeId, SseEmitter emitter, SseEmitter.SseEventBuilder event) {
        try {
            emitter.send(event);
        } catch (Exception ex) {
            // Uzilgan ulanish (varaq yopildi, proksi uzdi) — oddiy holat: ro'yxatdan chiqariladi, xato qaytarilmaydi.
            log.debug("SSE ulanish yopildi: xodim {}", employeeId);
            remove(employeeId, emitter);
            try {
                emitter.complete();
            } catch (Exception ignored) {
                // allaqachon yopilgan
            }
        }
    }

    private void evictOldest(Key employeeId) {
        Set<SseEmitter> set = emitters.get(employeeId);
        while (set != null && set.size() > MAX_PER_EMPLOYEE) {
            SseEmitter oldest = set.stream().min(Comparator.comparingLong(e -> opened.getOrDefault(e, Long.MAX_VALUE))).orElse(null);
            if (oldest == null) {
                return;
            }
            remove(employeeId, oldest);
            try {
                oldest.complete();
            } catch (Exception ignored) {
                // allaqachon yopilgan
            }
        }
    }

    private void remove(Key employeeId, SseEmitter emitter) {
        scopes.remove(emitter);
        opened.remove(emitter);
        tickets.remove(emitter);
        emitters.computeIfPresent(employeeId, (k, set) -> {
            set.remove(emitter);
            return set.isEmpty() ? null : set;
        });
    }
}
