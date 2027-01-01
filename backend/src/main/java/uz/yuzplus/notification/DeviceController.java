package uz.yuzplus.notification;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.CurrentActor;

/** HD1: mobil qurilma tokeni (Expo push). Kirgan har xodim o'z qurilmasini ro'yxatdan o'tkazadi; chiqishda — o'chiradi. */
@RestController
@Tag(name = "devices", description = "Mobil qurilma (push) tokenlari")
class DeviceController {

    static final int MAX_DEVICES = 10;

    enum Platform { ANDROID, IOS }

    record DeviceRequest(
            @NotBlank(message = "{validation.required}") @Size(max = 200)
            @Pattern(regexp = "^Expo(nent)?PushToken\\[[A-Za-z0-9_\\-]+\\]$", message = "{device.tokenInvalid}")
            @Schema(description = "ExponentPushToken[…]") String token,
            @NotNull(message = "{validation.required}") Platform platform) {}

    record DeviceRemoveRequest(@NotBlank(message = "{validation.required}") @Size(max = 200) String token) {}

    private final JdbcClient jdbc;
    private final CurrentActor currentActor;
    private final AuditLog audit;

    DeviceController(JdbcClient jdbc, CurrentActor currentActor, AuditLog audit) {
        this.jdbc = jdbc;
        this.currentActor = currentActor;
        this.audit = audit;
    }

    private long me() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized")).employeeId();
    }

    @PostMapping("/api/devices")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Qurilma tokenini ro'yxatdan o'tkazish", description = "Token boshqa xodimda bo'lsa — faqat u faol bo'lmasa (chiqqan yoki 30 kun ishlatilmagan) joriy xodimga o'tadi (XV-10).")
    @Transactional
    void register(@Valid @RequestBody DeviceRequest r) {
        long me = me();
        // Bir xodimning parallel roʻyxatdan oʻtkazishlari ketma-ket — chegara aniq saqlansin
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('device-token:' || :e, 0) # yuzplus_lock_salt())").param("e", String.valueOf(me))
                .query((rs, i) -> 1).list();
        // XV-10: boshqa xodimning FAOL tokeni (chiqmagan, oxirgi 30 kunda ishlatilgan) jimgina oʻtkazilmaydi —
        // bildirishnomalarni oʻgʻirlash/toʻxtatishga yoʻl qoʻymaslik uchun; urinish auditga yoziladi (javob — bir xil 204).
        int changed = jdbc.sql("""
                INSERT INTO device_token (employee_id, token, platform) VALUES (:e, :t, :p)
                ON CONFLICT (token) DO UPDATE SET employee_id = :e, platform = :p, active = true, last_seen_at = now()
                WHERE device_token.employee_id = :e OR NOT device_token.active
                   OR device_token.last_seen_at < now() - INTERVAL '30 days'""")
                .param("e", me).param("t", r.token()).param("p", r.platform().name())
                .update();
        if (changed == 0) {
            audit.record(new AuditEntry("device.tokenConflict", "device_token", null, null, Map.of("platform", r.platform().name()),
                    null));
            return;
        }
        // Xodimga koʻpi bilan MAX_DEVICES ta qurilma: eng eski ishlatilgani oʻchadi (hozirgisi doim qoladi;
        // tashqi employee_id — parallel boshqa xodimga oʻtgan token oʻchmasin)
        jdbc.sql("""
                DELETE FROM device_token WHERE employee_id = :e AND id IN (
                    SELECT id FROM device_token WHERE employee_id = :e
                    ORDER BY (token = :t) DESC, active DESC, last_seen_at DESC, id DESC OFFSET :max)""")
                .param("e", me).param("t", r.token()).param("max", MAX_DEVICES).update();
    }

    @PostMapping("/api/devices/remove")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Qurilma tokenini o'chirish (chiqishda)")
    @Transactional
    void remove(@Valid @RequestBody DeviceRemoveRequest r) {
        jdbc.sql("UPDATE device_token SET active = false WHERE token = :t AND employee_id = :e").param("t", r.token()).param("e", me()).update();
    }
}
