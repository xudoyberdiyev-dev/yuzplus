package uz.yuzplus.reporting.home;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.ScreenScope;

/**
 * TVM-1: televizor ekranlari — faqat «ekran kaliti» bilan ({@code X-Screen-Key}; xodim sessiyasida bu ruxsatlar yoʻq).
 * Ekran har {@link TvScreens#REFRESH_SECONDS} soniyada soʻraydi (SSE oʻrniga — televizor brauzerida va proksida barqaror).
 */
@RestController
@RequestMapping("/api/screen")
@Tag(name = "screen", description = "Televizor ekranlari")
class TvScreenController {

    private final TvScreens screens;

    TvScreenController(TvScreens screens) {
        this.screens = screens;
    }

    private static ScreenScope screen(Authentication auth) {
        if (auth != null && auth.getPrincipal() instanceof ScreenScope s) {
            return s;
        }
        throw YuzplusException.forbidden("auth.forbidden");
    }

    @GetMapping("/info")
    @PreAuthorize("hasAnyAuthority('SCREEN_WAREHOUSE', 'SCREEN_MANAGER')")
    @Operation(summary = "Ekran turi, nomi va filiali")
    TvScreens.Info info(Authentication auth) {
        return screens.info(screen(auth));
    }

    @GetMapping("/warehouse")
    @PreAuthorize("hasAuthority('SCREEN_WAREHOUSE')")
    @Operation(summary = "Ombor ekrani: navbat, yigʻilayotgan, kechikkan, keyingi bosqichlar, kun yetakchilari (top 3) — pul va tannarxsiz")
    TvScreens.Warehouse warehouse(Authentication auth) {
        return screens.warehouse(screen(auth));
    }

    @GetMapping("/manager")
    @PreAuthorize("hasAuthority('SCREEN_MANAGER')")
    @Operation(summary = "Rahbar ekrani: bugungi sotuv, kelgan pul, oylik reja, eʼtibor talab qiladigan narsalar")
    TvScreens.Manager manager(Authentication auth) {
        return screens.manager(screen(auth));
    }
}
