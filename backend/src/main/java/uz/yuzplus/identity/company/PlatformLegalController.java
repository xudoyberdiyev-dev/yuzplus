package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Locale;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.text.Texts;
import uz.yuzplus.shared.web.HeavyRequest;

/**
 * SA6-6: «Sozlamalar → Hujjatlar versiyalari» (super admin). Ruxsat — {@code settings.manage} (Qoidalar: «Sozlamalar — faqat Egasi»).
 * Eʼlon platforma auditiga (SA6-1 zanjiri) yoziladi; eʼlon qilingan versiya oʻzgarmaydi (bazada trigger).
 */
@RestController
@RequestMapping("/api/platform/legal")
@Tag(name = "platform", description = "Super admin")
class PlatformLegalController {

    record LegalPublished(long id) {}

    record LegalDraftCreated(long id) {}

    record LegalDraftPublish(@Schema(nullable = true, description = "Oʻqilgan rowVersion (mos kelmasa — 409)") Long rowVersion) {}

    private final PlatformLegal legal;
    private final PlatformAdmins admins;

    PlatformLegalController(PlatformLegal legal, PlatformAdmins admins) {
        this.legal = legal;
        this.admins = admins;
    }

    @GetMapping
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-6: hujjat versiyalari", description = "Har tur: amaldagi, rejalashtirilgan, arxiv versiyalar va qabul qilganlar soni.")
    PlatformLegal.LegalOverview overview() {
        return legal.overview();
    }

    @GetMapping("/{id}")
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-6: versiya matni")
    PlatformLegal.LegalDocumentText text(@PathVariable long id) {
        return legal.text(id);
    }

    @GetMapping("/{id}/not-accepted")
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-6: qabul qilmagan kompaniyalar", description = "Ishlayotgan (Faol + Sinov) kompaniyalar, ≤ 1000.")
    List<PlatformLegal.NotAccepted> notAccepted(@PathVariable long id) {
        return legal.notAccepted(id);
    }

    @PostMapping
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-6: yangi versiyani eʼlon qilish", description = "Kuchga kirish ≥ bugun + 30 kun (400); versiya va sana shu "
            + "turdagi oxirgisidan katta (409). Eʼlon qilingan versiya oʻzgarmaydi. Auditga yoziladi.")
    LegalPublished publish(@RequestBody PlatformLegal.NewLegalVersion body, HttpServletRequest request) {
        return new LegalPublished(legal.publish(body, admins.currentAccountId(), request.getRemoteAddr()));
    }

    // Eʼlon qilingan versiya — ommaviy hujjat: Sozlamalar (Egasi) va yangi kompaniya ustasi (Sotuv — mijozni tanishtirish uchun)
    @HeavyRequest
    @GetMapping(value = "/{id}/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    @PreAuthorize("@platformAdmins.can('settings.manage') or @platformAdmins.can('companies.create')")
    @Operation(summary = "SA6-6b: versiya PDF", description = "lang=ru — ruscha matn (boʻlmasa — oʻzbekcha); standart — oʻzbekcha (lotin).")
    ResponseEntity<byte[]> platformLegalPdf(@PathVariable long id, @RequestParam(required = false) String lang) {
        return legal.pdf(id, "ru".equals(lang) ? Locale.forLanguageTag("ru") : Texts.UZ).response();
    }

    @GetMapping("/current")
    @PreAuthorize("@platformAdmins.can('companies.create')")
    @Operation(summary = "SA6-6b: amaldagi versiyalar (yangi kompaniya ustasi)", description = "Har tur uchun kuchga kirgan versiya; "
            + "ustada belgilanadi va kompaniya yaratilganda uning nomidan qabul qilinadi.")
    List<PlatformLegal.CurrentLegal> legalCurrent() {
        return legal.current();
    }

    @PostMapping("/drafts")
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-6b: qoralama yaratish", description = "Tur majburiy, qolgani ixtiyoriy; shu turda ochiq qoralama boʻlsa — 409. "
            + "Qoralama hech kimga koʻrinmaydi va hech kimni bloklamaydi.")
    LegalDraftCreated legalDraftCreate(@RequestBody PlatformLegal.LegalDraftInput body, HttpServletRequest request) {
        return new LegalDraftCreated(legal.createDraft(body, admins.currentAccountId(), request.getRemoteAddr()));
    }

    @GetMapping("/drafts/{id}")
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-6b: qoralama matni", description = "Eʼlon qilingani — 404.")
    PlatformLegal.LegalDraftText legalDraft(@PathVariable long id) {
        return legal.draft(id);
    }

    @PutMapping("/drafts/{id}")
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-6b: qoralamani saqlash", description = "Eʼlon qilingani — 409 (oʻzgarmaydi); rowVersion mos kelmasa — 409.")
    void legalDraftUpdate(@PathVariable long id, @RequestBody PlatformLegal.LegalDraftInput body, HttpServletRequest request) {
        legal.updateDraft(id, body, admins.currentAccountId(), request.getRemoteAddr());
    }

    @DeleteMapping("/drafts/{id}")
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-6b: qoralamani oʻchirish", description = "Eʼlon qilingani — 409.")
    void legalDraftDelete(@PathVariable long id, HttpServletRequest request) {
        legal.deleteDraft(id, admins.currentAccountId(), request.getRemoteAddr());
    }

    @PostMapping("/drafts/{id}/publish")
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-6b: qoralamani eʼlon qilish", description = "Eʼlon qoidalari toʻliq tekshiriladi (≥ 30 kun — 400, tartib — 409); "
            + "versiya yoziladi va qoralama qotadi. Auditga yoziladi.")
    LegalPublished legalDraftPublish(@PathVariable long id, @RequestBody(required = false) LegalDraftPublish body, HttpServletRequest request) {
        return new LegalPublished(legal.publishDraft(id, body == null ? null : body.rowVersion(), admins.currentAccountId(), request.getRemoteAddr()));
    }
}
