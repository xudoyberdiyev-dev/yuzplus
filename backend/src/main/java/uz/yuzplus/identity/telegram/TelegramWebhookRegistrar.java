package uz.yuzplus.identity.telegram;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Ishga tushganda bot webhook'ini avtomatik roʻyxatdan oʻtkazadi: token, webhook sir kaliti va dastur manzili
 * (YUZPLUS_PUBLIC_URL) berilgan boʻlsa — Telegram «/start» va tasdiq tugmalarini {@code /api/telegram/webhook} ga yuboradi.
 * Biror qiymat boʻlmasa — hech narsa qilinmaydi. Sirlar logga yozilmaydi.
 */
@Component
class TelegramWebhookRegistrar {

    private static final Logger log = LoggerFactory.getLogger(TelegramWebhookRegistrar.class);

    private final TelegramBot bot;
    private final String secret;
    private final String appUrl;

    TelegramWebhookRegistrar(TelegramBot bot,
            @Value("${yuzplus.telegram.webhook-secret:}") String secret,
            @Value("${yuzplus.telegram.app-url:}") String appUrl) {
        this.bot = bot;
        this.secret = secret == null ? "" : secret.strip();
        this.appUrl = appUrl == null ? "" : appUrl.strip();
    }

    /** Roʻyxatdan oʻtkaziladigan manzil; sozlama yetarli boʻlmasa — null. */
    String webhookUrl() {
        if (!bot.enabled() || secret.isEmpty() || appUrl.isEmpty()) {
            return null;
        }
        String base = appUrl.endsWith("/") ? appUrl.substring(0, appUrl.length() - 1) : appUrl;
        return base + "/api/telegram/webhook";
    }

    @EventListener(ApplicationReadyEvent.class)
    void register() {
        String url = webhookUrl();
        if (url == null) {
            if (bot.enabled()) {
                log.warn("Telegram webhook roʻyxatdan oʻtkazilmadi: YUZPLUS_TELEGRAM_WEBHOOK_SECRET yoki YUZPLUS_PUBLIC_URL yoʻq");
            }
            return;
        }
        Thread.ofVirtual().name("telegram-webhook").start(() -> {
            boolean ok = bot.setWebhook(url, secret);
            if (ok) {
                log.info("Telegram webhook roʻyxatdan oʻtdi: {}", url);
            } else {
                log.warn("Telegram webhook roʻyxatdan oʻtmadi: {}", url);
            }
        });
    }
}
