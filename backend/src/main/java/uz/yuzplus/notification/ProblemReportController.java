package uz.yuzplus.notification;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.CurrentActor;

/** TK-14: «Muammo yuborish» — ekran rasmi + sahifa + izoh egasining Telegram chatiga. */
@RestController
@RequestMapping("/api/feedback")
@Tag(name = "feedback", description = "Muammo yuborish (TK-14)")
class ProblemReportController {

    private final ProblemReports reports;
    private final CurrentActor currentActor;

    ProblemReportController(ProblemReports reports, CurrentActor currentActor) {
        this.reports = reports;
        this.currentActor = currentActor;
    }

    /** Rasm (2 MB) + matn maydonlari + multipart sarlavhalari. */
    static final long MAX_REQUEST_BYTES = 2_300_000;

    private static boolean tooLong(String s, int max) {
        return s != null && s.length() > max;
    }

    @Schema(name = "ProblemReportResult")
    record ProblemReportResult(@Schema(description = "Telegram'ga yetkazildi; false — saqlandi, lekin yuborilmadi (Telegram sozlanmagan yoki javob bermadi)")
            boolean delivered) {}

    @PostMapping(value = "/problem", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Muammo yuborish",
            description = "Ekran rasmi (PNG/JPEG ≤ 2 MB), sahifa yoʻli (soʻrov parametrlarisiz), izoh (≤ 500). Xodim, rol, filial, kompaniya — sessiyadan. "
                    + "Cheklov: xodimga daqiqasiga 1 ta, kuniga 20 ta (429).")
    ProblemReportResult submit(@RequestParam("file") MultipartFile file, @RequestParam(value = "page", required = false) String page,
            @RequestParam(value = "comment", required = false) String comment, @RequestParam(value = "screen", required = false) String screen,
            HttpServletRequest request) throws IOException {
        var actor = currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
        if (request.getContentLengthLong() > MAX_REQUEST_BYTES) {
            throw YuzplusException.badRequest("feedback.fileSize", ProblemReports.MAX_BYTES / (1024 * 1024));
        }
        // Xom uzunlik — tozalash/regexdan OLDIN (katta matn bilan resurs band qilinmasin)
        if (tooLong(comment, 2000) || tooLong(page, 1000) || tooLong(screen, 500) || tooLong(request.getHeader("User-Agent"), 500)) {
            throw YuzplusException.badRequest("feedback.commentLength", ProblemReports.MAX_COMMENT);
        }
        if (file.getSize() > ProblemReports.MAX_BYTES) {
            throw YuzplusException.badRequest("feedback.fileSize", ProblemReports.MAX_BYTES / (1024 * 1024));
        }
        var result = reports.submit(actor, file.getBytes(), page, comment, screen, request.getHeader("User-Agent"));
        return new ProblemReportResult(result.delivered());
    }
}
