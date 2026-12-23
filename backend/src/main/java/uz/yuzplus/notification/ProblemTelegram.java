package uz.yuzplus.notification;

import org.springframework.stereotype.Component;
import uz.yuzplus.shared.error.SystemErrors;
import uz.yuzplus.shared.error.SystemErrors.TelegramDelivery;

/** TK-14: «Muammo yuborish» rasmini tizim Telegram chatiga (egasi) yuboradi — mavjud {@link SystemErrors} mijozi orqali (testda soxtalanadi). */
@Component
class ProblemTelegram {

    private final SystemErrors systemErrors;

    ProblemTelegram(SystemErrors systemErrors) {
        this.systemErrors = systemErrors;
    }

    TelegramDelivery send(byte[] image, String contentType, String caption) {
        return systemErrors.telegramPhoto(image, contentType, caption);
    }
}
