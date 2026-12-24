package uz.yuzplus.identity.company;

import org.springframework.stereotype.Component;

/**
 * SA4-1: platformadan xat yuborish interfeysi. Pochta xizmati hali tanlanmagan (SA1 dan ochiq savol — egasi) — shuning uchun yagona
 * amalga oshirish {@link Unconfigured}: {@link #configured()} = {@code false}, yuborish yoʻq. Xizmat tanlangach alohida bean (kalit/parol —
 * faqat env orqali, kodda emas) bilan almashtiriladi.
 */
interface PlatformMailer {

    /** Xizmat sozlanganmi (UI’da «Sozlanmagan» holati). */
    boolean configured();

    /**
     * Xat yuborish.
     *
     * @return yuborildimi; sozlanmagan xizmat — {@code false} (xato tashlamaydi, yuborish jurnaliga «oʻtkazib yuborildi» — SA4-2)
     */
    boolean send(String to, String subject, String body);

    @Component
    final class Unconfigured implements PlatformMailer {

        @Override
        public boolean configured() {
            return false;
        }

        @Override
        public boolean send(String to, String subject, String body) {
            return false;
        }
    }
}
