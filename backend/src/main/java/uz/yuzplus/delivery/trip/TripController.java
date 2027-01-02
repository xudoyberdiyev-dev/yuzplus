package uz.yuzplus.delivery.trip;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.delivery.trip.TripModels.PickupRequest;
import uz.yuzplus.delivery.trip.TripModels.HandedSale;
import uz.yuzplus.delivery.trip.TripModels.ReadyOrder;
import uz.yuzplus.delivery.trip.TripModels.TripDetail;
import uz.yuzplus.delivery.trip.TripModels.TripOptions;
import uz.yuzplus.delivery.trip.TripModels.StopOrderRequest;
import uz.yuzplus.delivery.trip.TripModels.TripRequest;
import uz.yuzplus.delivery.trip.TripModels.TripUpdate;
import uz.yuzplus.delivery.trip.TripModels.TripSummary;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.web.HeavyRequest;

/** Reyslar (RS) va hujjatlashtirish. Ruxsatlar (T12): ko'rish — shipments.view, reys tuzish/bekor qilish — shipments.trip. */
@RestController
@RequestMapping("/api/trips")
@Tag(name = "trips", description = "Reyslar")
class TripController {

    record ReasonRequest(@NotBlank(message = "{validation.required}") @Size(max = 300) String reason) {}

    record PickupResult(String waybillNumber) {}

    record LoadRequest(@Schema(nullable = true, description = "Berilmasa — hujjatdagi son; farq bo'lsa sabab majburiy")
            @jakarta.validation.constraints.Min(0) Integer places,
            @Schema(nullable = true, description = "HD1: «Farq bor» sababi") @Size(max = 300) String reason) {}

    record LoadAllResult(int loaded) {}

    record DebtRequestBody(@Schema(nullable = true) @Size(max = 300) String note) {}

    record DebtRequestResult(long id) {}

    record DecisionRequest(@Schema(nullable = true, description = "Rad etishda majburiy") @Size(max = 300) String reason) {}

    record OnlineConfirmRequest(@jakarta.validation.constraints.NotNull(message = "{validation.required}") Long accountId) {}

    record StartResult(List<String> sales) {}

    record HandoverResult(String sale) {}

    record DeliverRequest(@io.swagger.v3.oas.annotations.media.Schema(nullable = true, description = "Naqd olingan summa, masalan «25000.00»")
            @Size(max = 24) String cash,
            @Schema(nullable = true, description = "HD2: online summa (karta, Click, Payme, bank) — Kassir tasdig'ini kutadi") @Size(max = 24) String online,
            @Schema(nullable = true, description = "Online usuli (online > 0 bo'lsa majburiy)") TripPayments.OnlineMethod onlineMethod) {}

    record PhotoResult(long id) {}

    record FinishResult(TripModels.TripStatus status) {}

    record CashAcceptRequest(@jakarta.validation.constraints.NotNull(message = "{validation.required}") Long accountId) {}

    record CashAcceptResult(String payment) {}

    record TripCashAcceptRequest(
            @jakarta.validation.constraints.NotNull(message = "{validation.required}") Long accountId,
            @jakarta.validation.constraints.NotNull(message = "{validation.required}")
            @Schema(description = "Kassir sanagan summa") String received,
            @Schema(nullable = true, description = "Farq bo'lsa majburiy") @Size(max = 300) String note,
            @Schema(nullable = true, description = "Kam bo'lsa (a) «Mijoz toʻlamagan»: bekat va summa") @Size(max = 200) List<@Valid UnpaidShare> unpaid,
            @Schema(nullable = true, description = "Kam bo'lsa (b) «Haydovchi kamomadi» summasi; (a)+(b) = farq") @Size(max = 24) String shortage,
            @Schema(nullable = true, description = "Ortiqcha bo'lsa — qaysi bekat mijoziga (standart — oxirgisi)") Long overageStopId,
            @Schema(nullable = true, description = "HD2: har kutilayotgan yoʻl xarajatiga qaror (tasdiqlash / rad etish sabab bilan)")
            @Size(max = 200) List<@Valid ExpenseDecision> expenses) {}

    record ExpenseDecision(@jakarta.validation.constraints.NotNull(message = "{validation.required}") Long expenseId,
            @jakarta.validation.constraints.NotNull(message = "{validation.required}") Boolean approve,
            @Schema(nullable = true, description = "Rad etishda majburiy") @Size(max = 300) String reason) {}

    record UnpaidShare(@jakarta.validation.constraints.NotNull(message = "{validation.required}") Long stopId,
            @jakarta.validation.constraints.NotNull(message = "{validation.required}") @Size(max = 24) String amount) {}

    record ReturnedLine(@jakarta.validation.constraints.NotNull(message = "{validation.required}") Long saleLineId,
            @jakarta.validation.constraints.NotNull(message = "{validation.required}") @jakarta.validation.constraints.Min(0) Integer qty) {}

    record PartialRequest(@NotBlank(message = "{validation.required}") @Size(max = 300) String reason,
            @jakarta.validation.constraints.NotNull(message = "{validation.required}") @Size(min = 1, max = 200) List<@Valid ReturnedLine> lines,
            @io.swagger.v3.oas.annotations.media.Schema(nullable = true, description = "Naqd olingan summa (qolgan summagacha)") @Size(max = 24)
            String cash,
            @Schema(nullable = true, description = "HD2: online summa") @Size(max = 24) String online,
            @Schema(nullable = true) TripPayments.OnlineMethod onlineMethod) {}

    private final Trips trips;
    private final CurrentActor currentActor;
    private final TripSheetPdf sheet;

    private final TripPayments stopPayments;
    private final PickupHandovers pickups;

    TripController(Trips trips, TripSheetPdf sheet, CurrentActor currentActor, TripPayments stopPayments, PickupHandovers pickups) {
        this.pickups = pickups;
        this.stopPayments = stopPayments;
        this.trips = trips;
        this.sheet = sheet;
        this.currentActor = currentActor;
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    @GetMapping
    @PreAuthorize("hasAuthority('shipments.view')")
    @Operation(summary = "Reyslar", description = "active=true — Rejalashtirilgan, Yo'lda, Qaytish kutilmoqda.")
    List<TripSummary> list(@RequestParam(required = false) Long branchId, @RequestParam(defaultValue = "true") boolean active) {
        return trips.list(actor(), branchId, active);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('shipments.view')")
    @Operation(summary = "Reys")
    TripDetail get(@PathVariable long id) {
        return trips.find(actor(), id);
    }

    @HeavyRequest
    @GetMapping(value = "/{id}/sheet/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    @PreAuthorize("hasAuthority('shipments.view')")
    @Operation(summary = "Yo'l varaqasi — PDF (chop etish)")
    ResponseEntity<byte[]> sheetPdf(@PathVariable long id) {
        return sheet.render(actor(), id).response();
    }

    @GetMapping("/ready")
    @PreAuthorize("hasAuthority('shipments.view')")
    @Operation(summary = "Jo'natishga tayyor buyurtmalar", description = "«Hujjatlashtirilmoqda» holatidagilar.")
    List<ReadyOrder> ready(@RequestParam(required = false) Long branchId) {
        return trips.ready(actor(), branchId);
    }

    @GetMapping("/handed")
    @PreAuthorize("hasAuthority('shipments.view')")
    @Operation(summary = "Topshirilgan sotuvlar", description = "So'nggi 30 kun: o'zi olib ketdi yoki reys bilan (prototip «Topshirilgan»).")
    List<HandedSale> handed(@RequestParam(required = false) Long branchId) {
        return trips.handed(actor(), branchId);
    }

    @GetMapping("/options")
    @PreAuthorize("hasAuthority('shipments.trip')")
    @Operation(summary = "Mashina va haydovchilar", description = "Filialning faol mashinalari (band joylar bilan) va haydovchilari.")
    TripOptions options(@RequestParam long branchId) {
        return trips.options(actor(), branchId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('shipments.trip')")
    @Operation(summary = "Reys tuzish", description = "Sig'im tekshiruvi; har buyurtmaga nakladnoy raqami, «Yuklanmoqda».")
    TripDetail create(@Valid @RequestBody TripRequest r) {
        return trips.find(actor(), trips.create(actor(), r));
    }

    @PostMapping("/pickup")
    @PreAuthorize("hasAuthority('shipments.trip')")
    @Operation(summary = "«O'zi olib ketadi» — nakladnoy", description = "Reyssiz, «Yuklanmoqda»ga.")
    PickupResult pickup(@Valid @RequestBody PickupRequest r) {
        return new PickupResult(trips.pickup(actor(), r.orderId()));
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('shipments.trip')")
    @Operation(summary = "Reysni bekor qilish", description = "Faqat yuklash boshlanmagan «Rejalashtirilgan» reys.")
    TripDetail cancel(@PathVariable long id, @Valid @RequestBody ReasonRequest r) {
        trips.cancel(actor(), id, r.reason());
        return trips.find(actor(), id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('shipments.trip')")
    @Operation(summary = "Reys sarlavhasini tahrirlash", description = "Sana, haydovchi, mashina, ekspeditor, izoh — «Rejalashtirilgan», yuklash boshlanmagan.")
    TripDetail update(@PathVariable long id, @Valid @RequestBody TripUpdate r) {
        trips.update(actor(), id, r);
        return trips.find(actor(), id);
    }

    @PostMapping("/{id}/stops/order")
    @PreAuthorize("hasAuthority('shipments.trip')")
    @Operation(summary = "Bekatlar tartibi", description = "Faqat «Rejalashtirilgan» reys; barcha faol bekatlar yangi tartibda.")
    TripDetail reorder(@PathVariable long id, @Valid @RequestBody StopOrderRequest r) {
        trips.reorder(actor(), id, r.stopIds());
        return trips.find(actor(), id);
    }

    record AddOrdersRequest(@jakarta.validation.constraints.NotNull(message = "{validation.required}") @Size(min = 1, max = 100) List<Long> orderIds) {}

    @PostMapping("/{id}/orders")
    @PreAuthorize("hasAuthority('shipments.trip')")
    @Operation(summary = "Reysga buyurtma qo'shish", description = "Faqat «Rejalashtirilgan» reys; sig'im tekshiruvi; nakladnoy raqami, «Yuklanmoqda».")
    TripDetail addOrders(@PathVariable long id, @Valid @RequestBody AddOrdersRequest r) {
        trips.addOrders(actor(), id, r.orderIds());
        return trips.find(actor(), id);
    }

    @PostMapping("/{id}/orders/{orderId}/remove")
    @PreAuthorize("hasAuthority('shipments.trip')")
    @Operation(summary = "Reysdan buyurtmani olib tashlash",
            description = "Faqat «Rejalashtirilgan» reys, haydovchi qabul qilmagan buyurtma; buyurtma «Hujjatlashtirilmoqda»ga qaytadi.")
    TripDetail removeOrder(@PathVariable long id, @PathVariable long orderId, @Valid @RequestBody ReasonRequest r) {
        trips.removeOrder(actor(), id, orderId, r.reason());
        return trips.find(actor(), id);
    }

    @GetMapping("/mine")
    @PreAuthorize("hasAuthority('trip.driver')")
    @Operation(summary = "Reysim (haydovchi)", description = "Faol reys bo'lmasa — 204.")
    org.springframework.http.ResponseEntity<TripDetail> mine() {
        return trips.mine(actor()).map(org.springframework.http.ResponseEntity::ok)
                .orElseGet(() -> org.springframework.http.ResponseEntity.noContent().build());
    }

    @GetMapping("/mine/history")
    @PreAuthorize("hasAuthority('trip.driver')")
    @Operation(summary = "Yakunlangan reyslarim (haydovchi)", description = "O'z reyslari: yakunlangan va bekor qilingan, oxirgi 100 ta.")
    List<TripSummary> mineHistory() {
        return trips.mineHistory(actor());
    }

    @PostMapping("/{id}/stops/{stopId}/load")
    @PreAuthorize("hasAuthority('trip.driver')")
    @Operation(summary = "«Qabul qildim»", description = "Haydovchi buyurtmani joylar soni bo'yicha qabul qiladi.")
    TripDetail load(@PathVariable long id, @PathVariable long stopId, @Valid @RequestBody LoadRequest r) {
        trips.load(actor(), id, stopId, r.places(), r.reason());
        return trips.find(actor(), id);
    }

    @PostMapping("/{id}/load-all")
    @PreAuthorize("hasAuthority('trip.driver')")
    @Operation(summary = "«Hammasi toʻgʻri» (HD1)", description = "Belgilanmagan barcha buyurtmalar hujjatdagi joylar soni bilan qabul qilinadi.")
    LoadAllResult loadAll(@PathVariable long id) {
        return new LoadAllResult(trips.loadAll(actor(), id));
    }

    @PostMapping("/{id}/start")
    @PreAuthorize("hasAuthority('trip.driver')")
    @Operation(summary = "«Yuklab bo'lindi — reysni boshlash»", description = "Har buyurtmaga sotuv (SV) va hisob-faktura (HF); «Yo'lda».")
    StartResult start(@PathVariable long id) {
        return new StartResult(trips.start(actor(), id));
    }

    @PostMapping("/pickup/{orderId}/handover")
    @PreAuthorize("hasAuthority('shipments.ship')")
    @Operation(summary = "«O'zi olib ketadi» — mijoz olib chiqdi", description = "Sotuv va hisob-faktura; «Yetkazildi».")
    HandoverResult handover(@PathVariable long orderId) {
        if (pickups.proofRequired()) {
            // OLIB-RASM: «Yangi imkoniyatlar» yoqilgan — topshirish faqat isbot bilan (rasm + kim olib ketdi)
            throw YuzplusException.badRequest("pickup.photoRequired");
        }
        return new HandoverResult(trips.handover(actor(), orderId));
    }

    record ProofResult(@Schema(nullable = true, description = "Isbot yoʻq (eski topshirish yoki hali topshirilmagan) — null")
            PickupHandovers.PickupProof proof) {}

    @PostMapping(value = "/pickup/{orderId}/handover-proof", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('shipments.ship')")
    @Operation(summary = "OLIB-RASM: mijozga topshirish isbot bilan",
            description = "«Yangi imkoniyatlar» yoqilganda. photos — 1…3 ta rasm (JPEG/PNG/WEBP, ≤ 5 MB), receiverName — majburiy, "
                    + "receiverPhone va signature (imzo rasmi) — ixtiyoriy. Sotuv va hisob-faktura; «Yetkazildi». Takroriy soʻrov — oʻsha sotuv.")
    HandoverResult handoverProof(@PathVariable long orderId,
            @RequestParam(value = "photos", required = false) List<org.springframework.web.multipart.MultipartFile> photos,
            @RequestParam(value = "signature", required = false) org.springframework.web.multipart.MultipartFile signature,
            @RequestParam(value = "receiverName", required = false) String receiverName,
            @RequestParam(value = "receiverPhone", required = false) String receiverPhone) throws java.io.IOException {
        pickups.requireProofEnabled();
        if (photos != null && photos.size() > PickupHandovers.MAX_PHOTOS) {
            throw YuzplusException.badRequest("pickup.tooManyPhotos", PickupHandovers.MAX_PHOTOS);
        }
        List<PickupHandovers.Upload> shots = new java.util.ArrayList<>();
        for (var f : photos == null ? List.<org.springframework.web.multipart.MultipartFile>of() : photos) {
            shots.add(new PickupHandovers.Upload(f.getContentType(), f.getBytes()));
        }
        PickupHandovers.Upload sign = signature == null || signature.isEmpty() ? null
                : new PickupHandovers.Upload(signature.getContentType(), signature.getBytes());
        return new HandoverResult(pickups.handover(actor(), orderId, shots, sign, receiverName, receiverPhone));
    }

    @GetMapping("/pickup/{orderId}/proof")
    @PreAuthorize("hasAnyAuthority('orders.view', 'shipments.view')")
    @Operation(summary = "OLIB-RASM: «Topshirish isboti»", description = "Filial doirasida; isbot boʻlmasa proof = null.")
    ProofResult proof(@PathVariable long orderId) {
        return new ProofResult(pickups.proof(actor(), orderId).orElse(null));
    }

    @GetMapping("/pickup/{orderId}/proof/photos/{photoId}")
    @PreAuthorize("hasAnyAuthority('orders.view', 'shipments.view')")
    @Operation(summary = "OLIB-RASM: isbot rasmi")
    ResponseEntity<byte[]> proofPhoto(@PathVariable long orderId, @PathVariable long photoId) {
        PickupHandovers.Photo p = pickups.photo(actor(), orderId, photoId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(p.contentType()))
                .cacheControl(org.springframework.http.CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "sandbox; default-src 'none'")
                .header("Content-Disposition", "inline; filename=\"isbot-" + photoId + "." + switch (p.contentType()) {
                    case "image/png" -> "png";
                    case "image/webp" -> "webp";
                    default -> "jpg";
                } + "\"")
                .body(p.data());
    }

    @PostMapping(value = "/{id}/stops/{stopId}/photos", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('trip.driver')")
    @Operation(summary = "Yetkazish rasmi", description = "JPEG/PNG/WEBP, ≤ 5 MB. signature=true — mijoz imzosi (ixtiyoriy); receipt=true — online to'lov cheki (HD5).")
    PhotoResult photo(@PathVariable long id, @PathVariable long stopId, @RequestParam("file") org.springframework.web.multipart.MultipartFile file,
            @RequestParam(defaultValue = "false") boolean signature, @RequestParam(defaultValue = "false") boolean receipt) throws java.io.IOException {
        return new PhotoResult(trips.addPhoto(actor(), id, stopId, file.getContentType(), file.getBytes(), receipt ? "RECEIPT" : signature ? "SIGNATURE" : "PHOTO"));
    }

    @PostMapping("/{id}/stops/{stopId}/deliver")
    @PreAuthorize("hasAuthority('trip.driver')")
    @Operation(summary = "«Yetkazildi»", description = "Kamida 1 rasm majburiy; naqd to'lovda olingan summa.")
    TripDetail deliver(@PathVariable long id, @PathVariable long stopId, @Valid @RequestBody DeliverRequest r) {
        trips.deliver(actor(), id, stopId, r.cash(), r.online(), r.onlineMethod());
        return trips.find(actor(), id);
    }

    @PostMapping("/{id}/stops/{stopId}/undeliver")
    @PreAuthorize("hasAuthority('trip.driver')")
    @Operation(summary = "«Yetkazilmadi»", description = "Sabab majburiy; sotuv va qarz bekor, tovar «Qaytmoqda».")
    TripDetail undeliver(@PathVariable long id, @PathVariable long stopId, @Valid @RequestBody ReasonRequest r) {
        trips.undeliver(actor(), id, stopId, r.reason());
        return trips.find(actor(), id);
    }

    record PointRequest(@Schema(nullable = true) Long stopId, @jakarta.validation.constraints.NotNull(message = "{validation.required}") TripModels.PointKind kind,
            @jakarta.validation.constraints.NotNull(message = "{validation.required}") @jakarta.validation.constraints.DecimalMin("-90")
            @jakarta.validation.constraints.DecimalMax("90") java.math.BigDecimal lat,
            @jakarta.validation.constraints.NotNull(message = "{validation.required}") @jakarta.validation.constraints.DecimalMin("-180")
            @jakarta.validation.constraints.DecimalMax("180") java.math.BigDecimal lng,
            @Schema(nullable = true) @jakarta.validation.constraints.Min(0) Integer accuracy,
            @Schema(nullable = true, description = "Qurilma vaqti (oflayn navbat)") java.time.Instant recordedAt) {}

    @PostMapping("/{id}/points")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('trip.driver')")
    @Operation(summary = "GPS nuqta (HD1)", description = "Bir martalik joylashuv: «Yetib keldim» yoki bekat natijasi. Fon kuzatuvi yoʻq.")
    void point(@PathVariable long id, @Valid @RequestBody PointRequest r) {
        trips.addPoint(actor(), id, r.stopId(), r.kind(), r.lat(), r.lng(), r.accuracy(), r.recordedAt());
    }

    @PostMapping("/{id}/finish")
    @PreAuthorize("hasAuthority('trip.driver')")
    @Operation(summary = "«Reysni yakunlash»", description = "Qaytgan tovar yoki naqd pul bo'lsa — «Qaytish kutilmoqda».")
    FinishResult finish(@PathVariable long id) {
        return new FinishResult(trips.finish(actor(), id));
    }

    @GetMapping("/{id}/stops/{stopId}/lines")
    @PreAuthorize("hasAuthority('trip.driver')")
    @Operation(summary = "Manzildagi sotuv qatorlari (qisman yetkazish uchun)")
    List<uz.yuzplus.sales.OrderDispatch.SaleLine> stopLines(@PathVariable long id, @PathVariable long stopId) {
        return trips.stopLines(actor(), id, stopId);
    }

    @PostMapping("/{id}/stops/{stopId}/partial")
    @PreAuthorize("hasAuthority('trip.driver')")
    @Operation(summary = "Qisman yetkazildi: qaytgan qism QM (asl sotuv narxida), mijoz qarzi kamayadi, tovar «Qaytmoqda»")
    TripModels.TripDetail partial(@PathVariable long id, @PathVariable long stopId, @Valid @RequestBody PartialRequest r) {
        java.util.Map<Long, Integer> returned = new java.util.LinkedHashMap<>();
        for (ReturnedLine l : r.lines()) {
            returned.merge(l.saleLineId(), l.qty(), Integer::sum);
        }
        trips.partial(actor(), id, stopId, r.reason(), returned, r.cash(), r.online(), r.onlineMethod());
        return trips.find(actor(), id);
    }

    // ===== HD4: «Toʻliq qarzga» ruxsati =====

    @PostMapping("/{id}/stops/{stopId}/debt-request")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('trip.driver')")
    @Operation(summary = "«Toʻliq qarzga» ruxsat soʻrovi (HD4)", description = "Naqd buyurtma: menejer (Filial rahbari) yoki Direktor tasdiqlaydi.")
    DebtRequestResult requestDebt(@PathVariable long id, @PathVariable long stopId, @Valid @RequestBody DebtRequestBody r) {
        return new DebtRequestResult(stopPayments.requestDebt(actor(), id, stopId, r.note()));
    }

    @GetMapping("/debt-requests")
    @PreAuthorize("hasAuthority('approvals.branch') or hasAuthority('approvals.director')")
    @Operation(summary = "Qarzga ruxsat soʻrovlari (kutilayotgan)")
    List<TripPayments.DebtRequest> debtRequests(@RequestParam(required = false) Long branchId) {
        return stopPayments.debtRequests(actor(), branchId);
    }

    @PostMapping("/debt-requests/{requestId}/approve")
    @PreAuthorize("hasAuthority('approvals.branch') or hasAuthority('approvals.director')")
    @Operation(summary = "Qarzga ruxsat berish")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void approveDebt(@PathVariable long requestId) {
        stopPayments.decideDebt(actor(), requestId, true, null);
    }

    @PostMapping("/debt-requests/{requestId}/reject")
    @PreAuthorize("hasAuthority('approvals.branch') or hasAuthority('approvals.director')")
    @Operation(summary = "Qarzga ruxsatni rad etish", description = "Sabab majburiy.")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void rejectDebt(@PathVariable long requestId, @Valid @RequestBody DecisionRequest r) {
        stopPayments.decideDebt(actor(), requestId, false, r.reason());
    }

    // ===== HD5: online to'lov nazorati =====

    @GetMapping("/online")
    @PreAuthorize("hasAuthority('payments.mt')")
    @Operation(summary = "Tasdiqlanmagan online toʻlovlar (HD5)")
    List<TripPayments.OnlinePayment> pendingOnline(@RequestParam(required = false) Long branchId) {
        return stopPayments.pendingOnline(actor(), branchId);
    }

    @PostMapping("/online/{onlineId}/confirm")
    @PreAuthorize("hasAuthority('payments.mt')")
    @Operation(summary = "Online toʻlov tushdi", description = "MT (terminal/bank hisobi) o'tkaziladi — mijoz qarzi kamayadi.")
    CashAcceptResult confirmOnline(@PathVariable long onlineId, @Valid @RequestBody OnlineConfirmRequest r) {
        return new CashAcceptResult(stopPayments.confirmOnline(actor(), onlineId, r.accountId()));
    }

    @PostMapping("/online/{onlineId}/reject")
    @PreAuthorize("hasAuthority('payments.mt')")
    @Operation(summary = "Online toʻlov tushmadi", description = "Sabab majburiy; summa mijoz qarzida qoladi.")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void rejectOnline(@PathVariable long onlineId, @Valid @RequestBody DecisionRequest r) {
        stopPayments.rejectOnline(actor(), onlineId, r.reason());
    }

    @GetMapping("/online/{onlineId}/receipt")
    @PreAuthorize("hasAuthority('payments.mt')")
    @Operation(summary = "Online toʻlov cheki (rasm)")
    ResponseEntity<byte[]> onlineReceipt(@PathVariable long onlineId) {
        TripPayments.Receipt r = stopPayments.receipt(actor(), onlineId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(r.contentType()))
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "sandbox; default-src 'none'")
                .header("Content-Disposition", "inline; filename=\"chek-" + onlineId + "." + switch (r.contentType()) {
                    case "image/png" -> "png";
                    case "image/webp" -> "webp";
                    default -> "jpg";
                } + "\"")
                .body(r.data());
    }

    @GetMapping("/cash")
    @PreAuthorize("hasAuthority('payments.mt')")
    @Operation(summary = "Haydovchidagi pul", description = "Naqd olingan, Kassir hali qabul qilmagan summalar.")
    List<TripModels.DriverCash> driverCash(@RequestParam(required = false) Long branchId) {
        return trips.driverCash(actor(), branchId);
    }

    @PostMapping("/cash/{stopId}/accept")
    @PreAuthorize("hasAuthority('payments.mt')")
    @Operation(summary = "Haydovchidan pulni qabul qilish", description = "MT yoziladi va o'tkaziladi, mijoz qarzi kamayadi, pul kassaga tushadi.")
    CashAcceptResult acceptCash(@PathVariable long stopId, @Valid @RequestBody CashAcceptRequest r) {
        return new CashAcceptResult(trips.acceptCash(actor(), stopId, r.accountId()));
    }

    @PostMapping("/{id}/cash/accept")
    @PreAuthorize("hasAuthority('payments.mt')")
    @Operation(summary = "Haydovchidan pulni reys bo'yicha qabul qilish",
            description = "Kassir sanagan summa. Kutilgan = bekatlar naqdi + ochiq avans − tasdiqlangan yoʻl xarajatlari (HD2; manfiy — kassa "
                    + "haydovchiga toʻlaydi, received = kutilgan). Farq bo'lsa izoh majburiy; kam bo'lsa sabab: (a) mijoz to'lamagan (bekat bo'yicha) va/yoki "
                    + "(b) haydovchi kamomadi; ortiqcha — tanlangan bekat mijoziga.")
    TripModels.TripCashAccepted acceptTripCash(@PathVariable long id, @Valid @RequestBody TripCashAcceptRequest r) {
        List<Trips.Unpaid> unpaid = r.unpaid() == null ? List.of()
                : r.unpaid().stream().map(u -> new Trips.Unpaid(u.stopId(), parseMoney(u.amount()))).toList();
        return trips.acceptTripCash(actor(), id, r.accountId(), parseMoney(r.received()), r.note(), unpaid,
                r.shortage() == null || r.shortage().isBlank() ? null : parseMoney(r.shortage()), r.overageStopId(),
                r.expenses() == null ? List.of()
                        : r.expenses().stream().map(d -> new TripExpenses.Decision(d.expenseId(), d.approve(), d.reason())).toList());
    }

    private static Money parseMoney(String s) {
        try {
            return Money.of(s.strip().replaceAll("[\\s\\u00A0]", "").replace(',', '.'));
        } catch (NumberFormatException e) {
            throw YuzplusException.badRequest("trip.cashReceivedInvalid");
        }
    }
}
