package uz.yuzplus.notification;

/** YAI: kalitsiz rejim — eng mos qoʻllanma parchasini qaytaradi; kuchsiz moslikda «bilmayman». Tarmoqqa chiqmaydi. */
final class FakeAssistantProvider implements AssistantProvider {

    @Override
    public String source() {
        return "manual";
    }

    @Override
    public Reply ask(Request request) {
        if (request.snippets().isEmpty() || request.snippets().getFirst().score() < AssistantManual.MIN_SCORE) {
            return Reply.unknown();
        }
        AssistantManual.Entry e = request.snippets().getFirst().entry();
        return new Reply(Kind.ANSWER, AssistantPrompt.cut(e.title() + "\n" + e.text()), 0, 0);
    }
}
