package uz.yuzplus.identity.auth;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.identity.role.Roles;
import uz.yuzplus.identity.security.AuthService;
import uz.yuzplus.identity.security.MobileTokens;
import uz.yuzplus.identity.security.YuzplusPrincipal;
import uz.yuzplus.shared.feature.CompanyModule;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.tenant.PlatformDirectory;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * Haydovchi mobil ilovasi kirishi (M2): login + parol bir marta → qurilma tokeni (keyin ilovada PIN).
 * Keyingi soʻrovlar {@code Authorization: Bearer <token>} bilan; sessiya va CSRF ishlatilmaydi.
 */
@RestController
@RequestMapping("/api/mobile/auth")
@Tag(name = "mobile-auth", description = "Haydovchi mobil ilovasi kirishi")
class MobileAuthController {

    record MobileLoginRequest(
            @NotBlank(message = "{validation.required}") @Size(max = 64) String login,
            @NotBlank(message = "{validation.required}") @Size(max = 128) String password,
            @Schema(nullable = true, description = "Qurilma nomi (masalan, «Samsung A54 · Android 15»)") @Size(max = 160) String device) {}

    /** Vaqtinchalik parolni ilovaning oʻzida almashtirish: yangi parol talablari — {@link ChangePasswordRequest} bilan bir xil. */
    record MobilePasswordRequest(
            @NotBlank(message = "{validation.required}") @Size(max = 64) String login,
            @NotBlank(message = "{validation.required}") @Size(max = 128) String currentPassword,
            @NotBlank(message = "{validation.required}")
                    @Size(min = 8, max = 128, message = "{validation.password.length}")
                    @Pattern(regexp = "^(?=.*\\p{L})(?=.*\\d).*$", flags = Pattern.Flag.DOTALL, message = "{validation.password.chars}")
                    String newPassword,
            @Schema(nullable = true, description = "Qurilma nomi") @Size(max = 160) String device) {}

    record MobileLoginResponse(@Schema(description = "Qurilma tokeni — faqat bir marta qaytariladi") String token, MeResponse me) {}

    private final MobileTokens tokens;
    private final Roles roles;

    private final PlatformDirectory directory;

    private final MeFactory meFactory;

    private final Features features;

    MobileAuthController(MobileTokens tokens, Roles roles, PlatformDirectory directory, MeFactory meFactory, Features features) {
        this.features = features;
        this.meFactory = meFactory;
        this.directory = directory;
        this.tokens = tokens;
        this.roles = roles;
    }

    @PostMapping("/login")
    @Operation(summary = "Mobil ilovaga kirish (faqat haydovchi)")
    MobileLoginResponse login(@Valid @RequestBody MobileLoginRequest body, HttpServletRequest request) {
        // SA0-3: login → kompaniya; token shu kompaniyada yaratiladi (yoʻnaltirish — V159 trigger)
        return TenantContext.callAs(directory.forLogin(AuthService.normalizeLogin(body.login())), () -> {
            // KS1-2: «Haydovchi ilovasi» moduli oʻchiq kompaniyaga ilovadan kirib boʻlmaydi
            features.require(CompanyModule.DRIVER_APP);
            var issued = tokens.login(body.login(), body.password(), body.device());
            var p = (YuzplusPrincipal) issued.authentication().getPrincipal();
            noSession(request);
            return new MobileLoginResponse(issued.token(), meFactory.of(p));
        });
    }

    @PostMapping("/password")
    @Operation(summary = "Vaqtinchalik parol bilan kirib, yangi parol oʻrnatish va token olish (faqat haydovchi)")
    MobileLoginResponse password(@Valid @RequestBody MobilePasswordRequest body, HttpServletRequest request) {
        return TenantContext.callAs(directory.forLogin(AuthService.normalizeLogin(body.login())), () -> {
            features.require(CompanyModule.DRIVER_APP);
            var issued = tokens.loginWithNewPassword(body.login(), body.currentPassword(), body.newPassword(), body.device());
            var p = (YuzplusPrincipal) issued.authentication().getPrincipal();
            noSession(request);
            return new MobileLoginResponse(issued.token(), meFactory.of(p));
        });
    }

    /** Mobil ilova cookie ishlatmaydi — tasodifan yaratilgan sessiya saqlanmasin. */
    static void noSession(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session != null && session.isNew()) {
            session.invalidate();
        }
    }

    @PostMapping("/logout")
    @PreAuthorize("hasRole('DRIVER')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Mobil ilovadan chiqish — shu qurilma tokeni bekor qilinadi")
    void logout(
            @Parameter(hidden = true) @AuthenticationPrincipal YuzplusPrincipal principal,
            @Parameter(hidden = true) @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization) {
        tokens.logout(authorization.substring(7).strip(), principal);
    }
}
