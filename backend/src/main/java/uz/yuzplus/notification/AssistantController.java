package uz.yuzplus.notification;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;

/** YAI — AI yordamchi: Yordam oynasidagi savol-javob. Kalitlar: «Yangi imkoniyatlar» + «AI yordamchi». */
@RestController
@RequestMapping("/api/assistant")
@Tag(name = "assistant", description = "AI yordamchi (YAI)")
class AssistantController {

    record AskRequest(@NotBlank @Size(max = Assistant.MAX_QUESTION) String question, @Size(max = 1000) String page) {}

    @Schema(name = "AssistantAnswer")
    record AskResult(@Schema(description = "Savol yozuvi — «Yordam berdi» belgisi uchun") long id,
            @Schema(description = "false — qoʻllanmada javob topilmadi: «Muammo yuborish» taklif qilinadi") boolean answered,
            @Schema(nullable = true, description = "Javob matni (oddiy matn, qatorlar \\n bilan)") String answer,
            @Schema(description = "ai | manual | none") String source,
            @Schema(description = "Bugun yana nechta savol berish mumkin") int remainingToday) {}

    record HelpfulRequest(@NotNull Boolean helpful) {}

    @Schema(name = "AssistantQuestionStat")
    record QuestionStatRow(@Schema(description = "Yashirilgan savol matni") String question, long count, long unanswered, long notHelpful,
            Instant lastAsked) {}

    private final Assistant assistant;
    private final CurrentActor currentActor;

    AssistantController(Assistant assistant, CurrentActor currentActor) {
        this.assistant = assistant;
        this.currentActor = currentActor;
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    @PostMapping("/ask")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "AI yordamchiga savol",
            description = "Savol (≤ 500) va joriy sahifa yoʻli. Javob faqat qoʻllanmadan, faqat matn. STIR, telefon, karta, summa, pasport, "
                    + "e-pochta va hujjat raqamlari yuborishdan oldin yashiriladi; ism, manzil va mijoz nomi yashirilmaydi. Kalit oʻchiq — 403; cheklov — 429; AI javob bermasa — 503 (ikkalasida ham "
                    + "«Muammo yuborish»).")
    AskResult ask(@Valid @RequestBody AskRequest body) {
        var a = assistant.ask(actor(), body.question(), body.page());
        return new AskResult(a.id(), a.answered(), a.text(), a.source(), a.remainingToday());
    }

    @PostMapping("/{id}/helpful")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "«Yordam berdi» belgisi", description = "Faqat oʻz savoli.")
    void helpful(@PathVariable long id, @Valid @RequestBody HelpfulRequest body) {
        assistant.helpful(actor(), id, body.helpful());
    }

    @GetMapping("/questions")
    @PreAuthorize("hasAuthority('settings.edit')")
    @Operation(summary = "Koʻp soʻralgan va javobsiz savollar", description = "Egasi/Direktor uchun; savol matni yashirilgan holda.")
    List<QuestionStatRow> questions(@RequestParam(defaultValue = "30") int days) {
        assistant.requireOn();
        int d = Math.max(1, Math.min(days, 180));
        return assistant.stats(d).stream()
                .map(s -> new QuestionStatRow(s.question(), s.count(), s.unanswered(), s.notHelpful(), s.lastAsked()))
                .toList();
    }
}
