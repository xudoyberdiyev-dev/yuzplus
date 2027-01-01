package uz.yuzplus.identity.company;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.telegram.BotToken;
import uz.yuzplus.shared.telegram.TelegramNotifier;

/**
 * SA4-2: platforma xabarlarini Telegram orqali yuborish — mavjud bot ({@code yuzplus.telegram.bot-token}, faqat env). Qabul qiluvchi —
 * joriy kompaniya kontekstidagi xodim (bot bilan bogʻlangan, faol). Chat id chaqiruvchiga qaytarilmaydi va jurnalga yozilmaydi.
 */
interface PlatformTelegram {

    enum Outcome {
        SENT,
        /** Xodim Telegram’ni bogʻlamagan yoki faol emas. */
        NOT_LINKED,
        /** Bot javob bermadi / xato. */
        FAILED
    }

    /** Xabar ostidagi inline tugma (havola). */
    record Button(String text, String url) {}

    /** Bot tokeni berilgan va koʻrinishi toʻgʻrimi. */
    boolean configured();

    /** Joriy kompaniya ({@code TenantContext}) xodimiga oddiy matn; chaqiruvchi shu kompaniya ulanishida (tranzaksiyada) boʻlishi kerak. */
    Outcome send(long employeeId, String text);

    /** {@link #send(long, String)} + havolali tugma. */
    Outcome send(long employeeId, String text, Button button);

    @Component
    final class Bot implements PlatformTelegram {

        private final TelegramNotifier notifier;
        private final JdbcClient jdbc;
        private final boolean configured;

        Bot(TelegramNotifier notifier, JdbcClient jdbc, @Value("${yuzplus.telegram.bot-token:}") String token) {
            this.notifier = notifier;
            this.jdbc = jdbc;
            this.configured = !BotToken.clean(token).isEmpty();
        }

        @Override
        public boolean configured() {
            return configured;
        }

        @Override
        public Outcome send(long employeeId, String text) {
            boolean linked = Boolean.TRUE.equals(jdbc.sql("""
                            SELECT EXISTS (SELECT 1 FROM employee_telegram t JOIN employee e ON e.id = t.employee_id
                                           WHERE t.employee_id = :e AND e.status = 'ACTIVE')""")
                    .param("e", employeeId).query(Boolean.class).single());
            if (!linked) {
                return Outcome.NOT_LINKED;
            }
            return notifier.personal(employeeId, text, null, null) ? Outcome.SENT : Outcome.FAILED;
        }

        @Override
        public Outcome send(long employeeId, String text, Button button) {
            if (!linked(employeeId)) {
                return Outcome.NOT_LINKED;
            }
            return notifier.personalLink(employeeId, text, button.text(), button.url()) ? Outcome.SENT : Outcome.FAILED;
        }

        private boolean linked(long employeeId) {
            return Boolean.TRUE.equals(jdbc.sql("""
                            SELECT EXISTS (SELECT 1 FROM employee_telegram t JOIN employee e ON e.id = t.employee_id
                                           WHERE t.employee_id = :e AND e.status = 'ACTIVE')""")
                    .param("e", employeeId).query(Boolean.class).single());
        }
    }
}
