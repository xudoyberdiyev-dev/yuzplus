package uz.yuzplus.notification;

import java.util.List;

/**
 * YAI: javob beruvchi. {@code YUZPLUS_AI_API_KEY} boʻsh — {@link FakeAssistantProvider} (qoʻllanma parchasi), bor —
 * {@link AnthropicAssistantProvider}. Provayder hech qanday amal bajarmaydi — faqat matn qaytaradi.
 */
interface AssistantProvider {

    /**
     * AI’ga boradigan hamma narsa shu yerda (boshqa hech narsa): yashirilgan savol, rol nomi, sahifa nomi, javob tili, rolning
     * qoʻllanma parchalari va sahifalari. Xodim ismi, kompaniya, filial, mijoz/hujjat maʼlumoti — YOʻQ.
     */
    record Request(String question, String roleName, String pageName, String language, List<AssistantManual.Hit> snippets,
            List<String> pages) {}

    enum Kind {
        ANSWER,
        UNKNOWN,
        ERROR
    }

    record Reply(Kind kind, String text, int inputTokens, int outputTokens) {

        static Reply unknown() {
            return new Reply(Kind.UNKNOWN, null, 0, 0);
        }

        static Reply error() {
            return new Reply(Kind.ERROR, null, 0, 0);
        }
    }

    /** Manba nomi jurnal va javob uchun: «ai» yoki «manual». */
    String source();

    Reply ask(Request request);
}
