package uz.yuzplus.reporting.prefs;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.CurrentActor;

@RestController
@Tag(name = "reports", description = "Hisobotlar")
class ReportPrefsController {

    record FavoriteBody(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) String reportKey, boolean favorite) {}

    record FilterBody(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) String reportKey,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name, Map<String, String> params) {}

    private final ReportPrefs prefs;
    private final CurrentActor currentActor;

    ReportPrefsController(ReportPrefs prefs, CurrentActor currentActor) {
        this.prefs = prefs;
        this.currentActor = currentActor;
    }

    private long me() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized")).employeeId();
    }

    @GetMapping("/api/reports/prefs")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Hisobotlar: mening sevimlilarim va saqlangan filtrlarim", description = "Faqat joriy foydalanuvchiniki.")
    ReportPrefs.PrefsView get() {
        return prefs.get(me());
    }

    @PutMapping("/api/reports/prefs/favorites")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Hisobotni sevimlilarga qoʻshish / olib tashlash", description = "Javob — yangilangan sevimlilar roʻyxati.")
    List<String> favorite(@RequestBody FavoriteBody b) {
        return prefs.setFavorite(me(), b.reportKey(), b.favorite());
    }

    @PostMapping("/api/reports/prefs/filters")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Joriy filtrlarni nom bilan saqlash",
            description = "Bir hisobotda bir xil nom — yangilanadi; hisobotga 20 tagacha; parametrlar 4 KB gacha.")
    ReportPrefs.SavedFilter saveFilter(@RequestBody FilterBody b) {
        return prefs.saveFilter(me(), b.reportKey(), b.name(), b.params());
    }

    @DeleteMapping("/api/reports/prefs/filters/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Saqlangan filtrni oʻchirish", description = "Faqat oʻz filtri.")
    void deleteFilter(@PathVariable long id) {
        prefs.deleteFilter(me(), id);
    }
}
