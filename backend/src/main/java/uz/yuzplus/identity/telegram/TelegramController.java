package uz.yuzplus.identity.telegram;

import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.CurrentActor;

/** V5-5: Telegramni profilga ulash va bot webhook'i (tasdiq tugmalari). */
@RestController
@Tag(name = "profile", description = "Profil")
class TelegramController {

    private static final Logger log = LoggerFactory.getLogger(TelegramController.class);

    private final TelegramApprovals telegram;
    private final CurrentActor currentActor;
    private final JsonMapper json;
    private final String secret;

    TelegramController(TelegramApprovals telegram, CurrentActor currentActor, JsonMapper json,
            @Value("${yuzplus.telegram.webhook-secret:}") String secret) {
        this.telegram = telegram;
        this.currentActor = currentActor;
        this.json = json;
        this.secret = secret == null ? "" : secret.strip();
    }

    private long me() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized")).employeeId();
    }

    @GetMapping("/api/me/telegram")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Telegram ulanganmi (tasdiq xabarlari uchun)")
    TelegramApprovals.TelegramLink myTelegram() {
        long me = me();
        TelegramApprovals.TelegramLink link = telegram.status(me);
        if (uz.yuzplus.shared.audit.AuditLog.hidesPersonalOf(me)) {
            // SA5-2: yordam seansida ruxsat bergan xodimning Telegram hisobi koʻrsatilmaydi
            return new TelegramApprovals.TelegramLink(false, null, null, link.available(), null, null);
        }
        return link;
    }

    @PostMapping("/api/me/telegram/link")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Telegramni ulash: bir martalik havola (15 daqiqa) — botda /start <kod>")
    TelegramApprovals.TelegramLink linkTelegram() {
        return telegram.newCode(me());
    }

    @DeleteMapping("/api/me/telegram")
    @PreAuthorize("isAuthenticated()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Telegramni uzish")
    void unlinkTelegram() {
        telegram.unlink(me());
    }

    /** Bot webhook: faqat X-Telegram-Bot-Api-Secret-Token mos kelsa (sir berilmagan boʻlsa — oʻchiq, 404). */
    @Hidden
    @PostMapping("/api/telegram/webhook")
    ResponseEntity<Void> telegramWebhook(@RequestHeader(name = "X-Telegram-Bot-Api-Secret-Token", required = false) String token,
            @RequestBody String body) {
        if (secret.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        if (token == null || !MessageDigest.isEqual(secret.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        try {
            telegram.handle(json.readTree(body));
        } catch (RuntimeException e) {
            log.warn("Telegram webhook: {}", e.getMessage());
        }
        return ResponseEntity.ok().build();
    }
}
