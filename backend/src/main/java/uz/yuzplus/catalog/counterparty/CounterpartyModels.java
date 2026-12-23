package uz.yuzplus.catalog.counterparty;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;

/** Kontragent API shakllari. Pul — satr ({@code "15000000.00"}), float ishlatilmaydi. */
final class CounterpartyModels {

    private CounterpartyModels() {}

    enum Role { CUSTOMER, SUPPLIER, ALL }

    enum Status { ACTIVE, BLOCKED, INACTIVE, ALL }

    /** Ro'yxat saralash ustuni (SPEC 4 «Jadvallar standarti»). */
    enum SortField { NAME, TIN, REGION, LICENSE }

    enum PaymentType { CASH, TRANSFER, ONLINE }

    /** Kontragent turi (prototip: Dorixona, Klinika, Shifoxona, Distribyutor, Ishlab chiqaruvchi). */
    enum Kind { PHARMACY, CLINIC, HOSPITAL, DISTRIBUTOR, MAKER }

    record Ref(long id, String name) {}

    record CounterpartyRow(
            long id,
            String tin,
            String name,
            @Schema(nullable = true) String legalName,
            boolean customer,
            boolean supplier,
            @Schema(nullable = true) String region,
            @Schema(nullable = true) String phone,
            @Schema(nullable = true, description = "Eng uzoq amal qiladigan litsenziya muddati") LocalDate licenseValidUntil,
            boolean blocked,
            boolean active,
            @Schema(nullable = true) uz.yuzplus.shared.text.SearchMatch match,
            @Schema(nullable = true, description = "V2-M2: masʼul menejer") Ref manager) {}

    record CounterpartyPage(List<CounterpartyRow> items, long total, int page, int size) {}

    record License(long id, String number, String kind, @Schema(nullable = true) LocalDate issuedOn,
            @Schema(nullable = true) LocalDate validUntil, boolean controlledAllowed) {}

    record Contract(long id, long branchId, String number, @Schema(nullable = true) LocalDate signedOn,
            @Schema(nullable = true) LocalDate validUntil, @Schema(nullable = true) String note) {}

    record Terms(
            long branchId,
            @Schema(nullable = true, description = "Kredit limiti, so'm") String creditLimit,
            @Schema(nullable = true) Integer paymentDays,
            @Schema(nullable = true) Ref priceType,
            @Schema(nullable = true) Integer minShelfLifeDays,
            @Schema(nullable = true) Ref operator,
            @Schema(nullable = true) Integer supplierPaymentDays,
            @Schema(nullable = true) PaymentType defaultPaymentType,
            @Schema(nullable = true) Ref supplyEmployee,
            @Schema(nullable = true, description = "Mijozning standart chegirmasi, % (buyurtma qatoriga avtomatik)") String discountPct,
            @Schema(nullable = true, description = "Yetkazib beruvchining yetkazish muddati, kun") Integer supplierDeliveryDays,
            @Schema(nullable = true, description = "Mijozning shu filialdagi savdo zonasi (O6)") Ref salesZone) {}

    record CounterpartyDetail(
            long id,
            String tin,
            String name,
            @Schema(nullable = true) String legalName,
            boolean customer,
            boolean supplier,
            @Schema(nullable = true) Kind kind,
            @Schema(nullable = true) Ref region,
            @Schema(nullable = true) String address,
            @Schema(nullable = true) String phone,
            @Schema(nullable = true) String contactPerson,
            @Schema(nullable = true) String email,
            @Schema(nullable = true) String bankName,
            @Schema(nullable = true) String bankAccount,
            @Schema(nullable = true) String bankMfo,
            @Schema(nullable = true) String vatCode,
            @Schema(nullable = true) String note,
            boolean blocked,
            @Schema(nullable = true) String blockedReason,
            boolean active,
            List<License> licenses,
            @Schema(description = "Kontakt shaxslar (tartib bo'yicha)") List<Contact> contacts,
            @Schema(description = "Faqat xodim ko'ra oladigan filiallar") List<Contract> contracts,
            @Schema(description = "Faqat xodim ko'ra oladigan filiallar") List<Terms> terms,
            @Schema(nullable = true, description = "G'azna hisob raqami (byudjet tashkilotlari, FT6)") String treasuryAccount,
            @Schema(nullable = true, description = "G'azna STIR (FT6)") String treasuryTin,
            @Schema(nullable = true, description = "HT-1: tuman / shahar") Ref district,
            @Schema(nullable = true, description = "HT-1/HT-3: xaritadagi nuqta") GeoPoint point,
            @Schema(nullable = true, description = "V2-M2: masʼul menejer (NULL — masʼuli yoʻq)") Ref manager) {}

    /** HT-1: nuqtani qoʻlda belgilash (mijoz kartasida). */
    record PointRequest(
            @jakarta.validation.constraints.NotNull(message = "{validation.required}") @jakarta.validation.constraints.DecimalMin("-90") @jakarta.validation.constraints.DecimalMax("90") java.math.BigDecimal lat,
            @jakarta.validation.constraints.NotNull(message = "{validation.required}") @jakarta.validation.constraints.DecimalMin("-180") @jakarta.validation.constraints.DecimalMax("180") java.math.BigDecimal lng) {}

    /** HT: mijoz nuqtasi — kenglik/uzunlik (satr, 6 xona), manba (DRIVER / AGENT / MANUAL) va vaqti. */
    record GeoPoint(String lat, String lng, String source, java.time.Instant at) {}

    record CounterpartyRequest(
            @NotBlank(message = "{validation.required}") @Pattern(regexp = "^([0-9]{9}|[0-9]{14})$", message = "{validation.counterpartyTin}") String tin,
            @NotBlank(message = "{validation.required}") @Size(max = 300) String name,
            @Schema(nullable = true) @Size(max = 300) String legalName,
            boolean customer,
            boolean supplier,
            @Schema(nullable = true) Kind kind,
            @Schema(nullable = true) Long regionId,
            @Schema(nullable = true) @Size(max = 500) String address,
            @Schema(nullable = true) @Size(max = 64) String phone,
            @Schema(nullable = true) @Size(max = 200) String contactPerson,
            @Schema(nullable = true) @Size(max = 200) @Pattern(regexp = "^$|^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$", message = "{validation.email}") String email,
            @Schema(nullable = true) @Size(max = 200) String bankName,
            @Schema(nullable = true) @Pattern(regexp = "^$|^[0-9]{20}$", message = "{validation.bankAccount}") String bankAccount,
            @Schema(nullable = true) @Pattern(regexp = "^$|^[0-9]{5}$", message = "{validation.bankMfo}") String bankMfo,
            @Schema(nullable = true) @Pattern(regexp = "^$|^[0-9]{12}$", message = "{validation.vatCode}") String vatCode,
            @Schema(nullable = true) @Size(max = 1000) String note,
            @Schema(nullable = true, description = "Kontakt shaxslar — berilsa ro'yxat to'liq almashtiriladi (birinchisi — contactPerson); "
                    + "null — o'zgarmaydi") @Valid @Size(max = 20) List<ContactRequest> contacts,
            @Schema(nullable = true, description = "G'azna hisob raqami (20–27 raqam); null — o'zgarmaydi, bo'sh — o'chiriladi")
            @Pattern(regexp = "^$|^[0-9]{20,27}$", message = "{validation.treasuryAccount}") String treasuryAccount,
            @Schema(nullable = true, description = "G'azna STIR (9 raqam); null — o'zgarmaydi, bo'sh — o'chiriladi")
            @Pattern(regexp = "^$|^[0-9]{9}$", message = "{validation.tin}") String treasuryTin) {

        public CounterpartyRequest(String tin, String name, String legalName, boolean customer, boolean supplier, Kind kind, Long regionId,
                String address, String phone, String contactPerson, String email, String bankName, String bankAccount, String bankMfo,
                String vatCode, String note, List<ContactRequest> contacts) {
            this(tin, name, legalName, customer, supplier, kind, regionId, address, phone, contactPerson, email, bankName, bankAccount, bankMfo,
                    vatCode, note, contacts, null, null);
        }
    }

    record Contact(String name, @Schema(nullable = true) String position, @Schema(nullable = true) String phone) {}

    record ContactRequest(
            @NotBlank(message = "{validation.required}") @Size(max = 200) String name,
            @Schema(nullable = true) @Size(max = 200) String position,
            @Schema(nullable = true) @Size(max = 64) String phone) {}

    record ReasonRequest(@NotBlank(message = "{validation.required}") @Size(max = 300) String reason) {}

    record LicenseRequest(
            @NotBlank(message = "{validation.required}") @Size(max = 100) String number,
            @NotBlank(message = "{validation.required}") @Size(max = 200) String kind,
            @Schema(nullable = true) LocalDate issuedOn,
            @Schema(nullable = true) LocalDate validUntil,
            boolean controlledAllowed) {}

    record ContractRequest(
            @NotNull(message = "{validation.required}") Long branchId,
            @NotBlank(message = "{validation.required}") @Size(max = 100) String number,
            @Schema(nullable = true) LocalDate signedOn,
            @Schema(nullable = true) LocalDate validUntil,
            @Schema(nullable = true) @Size(max = 500) String note) {}

    record TermsRequest(
            @Schema(nullable = true, description = "So'm, masalan 15000000 yoki 15000000.50")
                    @Pattern(regexp = "^$|^\\d{1,16}(\\.\\d{1,2})?$", message = "{validation.money}") String creditLimit,
            @Schema(nullable = true) @Min(0) @Max(365) Integer paymentDays,
            @Schema(nullable = true) Long priceTypeId,
            @Schema(nullable = true) @Min(0) @Max(3650) Integer minShelfLifeDays,
            @Schema(nullable = true) Long operatorId,
            @Schema(nullable = true) @Min(0) @Max(365) Integer supplierPaymentDays,
            @Schema(nullable = true) PaymentType defaultPaymentType,
            @Schema(nullable = true) Long supplyEmployeeId,
            @Schema(nullable = true, description = "Standart chegirma, % (0–99.99)")
                    @jakarta.validation.constraints.DecimalMin("0") @jakarta.validation.constraints.DecimalMax("99.99")
                    @jakarta.validation.constraints.Digits(integer = 2, fraction = 2) java.math.BigDecimal discountPct,
            @Schema(nullable = true) @Min(0) @Max(365) Integer supplierDeliveryDays,
            @Schema(nullable = true, description = "Savdo zonasi (O6): shu filialning faol zonasi; filialda zona bo'lsa mijoz uchun majburiy")
                    Long salesZoneId) {}

    /** «Mijozlarga biriktirish» (prototip Prices → Narx turlari): mijoz va shu filialdagi joriy narx turi (NULL — bazaviy). */
    record PriceTypeCustomer(long id, String name, String tin, @Schema(nullable = true) Long priceTypeId,
            @Schema(nullable = true, description = "Joriy narx turi nomi; NULL — bazaviy") String priceType) {}

    record PriceTypeCustomers(List<PriceTypeCustomer> items, long total,
            @Schema(description = "Shu filialda shu narx turiga biriktirilgan mijozlar soni") long attached) {}

    record PriceTypeAttachRequest(@NotNull(message = "{validation.required}") Long branchId,
            @NotNull(message = "{validation.required}") Long priceTypeId,
            @NotNull @Size(max = 5000) List<Long> attach,
            @NotNull @Size(max = 5000) List<Long> detach) {}

    record PriceTypeAttachResult(@Schema(description = "Narx turi o'zgargan mijozlar soni") int changed) {}

    /** V2-M2: ommaviy biriktirish doirasi. FROM_EMPLOYEE — bir xodimning barcha mijozlarini boshqasiga oʻtkazish. */
    enum ManagerScope { ALL, BRANCH, ZONE, SELECTED, FROM_EMPLOYEE }

    /** V2-M2: bitta mijozga masʼul (NULL — olib tashlash). */
    record ManagerRequest(@Schema(nullable = true, description = "Faol xodim; NULL — masʼulni olib tashlash") Long employeeId) {}

    record ManagerAssignRequest(
            @NotNull(message = "{validation.required}") ManagerScope scope,
            @Schema(nullable = true, description = "Yangi masʼul (faol xodim); NULL — masʼulni olib tashlash") Long employeeId,
            @Schema(nullable = true, description = "BRANCH: shu filialda sharti bor mijozlar") Long branchId,
            @Schema(nullable = true, description = "ZONE: shu savdo zonasidagi mijozlar") Long zoneId,
            @Schema(nullable = true, description = "SELECTED: tanlangan mijozlar") @Size(max = 5000) List<Long> ids,
            @Schema(nullable = true, description = "FROM_EMPLOYEE: kimdan oʻtkaziladi") Long fromEmployeeId,
            @Schema(nullable = true, description = "true — faqat masʼuli yoʻq mijozlar (ALL/BRANCH/ZONE/SELECTED); NULL — false")
                    Boolean onlyUnassigned,
            @Schema(nullable = true, description = "true — hech narsa oʻzgarmaydi, faqat nechta mijozga taʼsir qilishi qaytadi; NULL — false")
                    Boolean dryRun) {}

    record ManagerAssignResult(@Schema(description = "Masʼuli oʻzgargan (dryRun — oʻzgaradigan) mijozlar soni") int changed) {}
}
