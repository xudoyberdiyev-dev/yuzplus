package uz.yuzplus.identity.auth;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.identity.organization.Organization;
import uz.yuzplus.identity.profile.ProfileController;
import uz.yuzplus.identity.role.Roles;
import uz.yuzplus.identity.security.YuzplusPrincipal;
import uz.yuzplus.notification.MessageController;
import uz.yuzplus.notification.NotificationController;
import uz.yuzplus.reporting.home.NavBadges;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;

/**
 * TZ5-1: dastur qobigʻi (sidebar, topbar) uchun bitta soʻrov — oltita alohida soʻrov oʻrniga ({@code /api/auth/me}, {@code /api/profile},
 * {@code /api/branches}, {@code /api/nav/badges}, {@code /api/messages/unread}, {@code /api/notifications}). Har qism oʻsha endpoint bilan
 * aynan bir xil maʼlumot va ruxsat qoidasi bilan hisoblanadi: xabarlar soni faqat {@code messages.use} ruxsati borlarga (aks holda null),
 * filiallar — foydalanuvchi koʻra oladiganlari, nishonlar — {@link NavBadges} ichidagi ruxsat va filial filtri bilan. Eski endpointlar qoladi
 * (mobil ilova va yangilash soʻrovlari uchun).
 */
@RestController
@Tag(name = "auth", description = "Tizimga kirish va sessiya")
class ShellController {

    record ShellView(
            MeResponse me,
            ProfileController.Profile profile,
            List<Organization.Branch> branches,
            NavBadges.NavBadgesView badges,
            @Schema(nullable = true, description = "null — messages.use ruxsati yoʻq") MessageController.UnreadCounts unread,
            NotificationController.NotificationList notifications) {}

    private final Roles roles;
    private final ProfileController profile;
    private final Organization organization;
    private final NavBadges badges;
    private final MessageController messages;
    private final NotificationController notifications;
    private final CurrentActor currentActor;

    private final Features features;

    ShellController(Roles roles, ProfileController profile, Organization organization, NavBadges badges, MessageController messages,
            NotificationController notifications, CurrentActor currentActor, Features features) {
        this.features = features;
        this.roles = roles;
        this.profile = profile;
        this.organization = organization;
        this.badges = badges;
        this.messages = messages;
        this.notifications = notifications;
        this.currentActor = currentActor;
    }

    @GetMapping("/api/shell")
    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true)
    @Operation(summary = "Dastur qobigʻi bitta soʻrovda",
            description = "Joriy foydalanuvchi, profil, filiallar, sidebar nishonlari, oʻqilmagan xabarlar va bildirishnomalar — har biri oʻz "
                    + "endpointi bilan bir xil ruxsat va filial filtri bilan.")
    ShellView get(@RequestParam(required = false) Long branchId,
            @Parameter(hidden = true) Authentication auth) {
        YuzplusPrincipal principal = (YuzplusPrincipal) auth.getPrincipal();
        Actor actor = currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
        Set<String> authorities = auth.getAuthorities().stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
        return new ShellView(
                MeResponse.of(principal, roles.home(principal.roleCode()), features.enabledKeys()),
                profile.get(),
                organization.branches().stream().filter(b -> actor.canAccessBranch(b.id())).toList(),
                badges.get(actor, authorities, branchId),
                authorities.contains("messages.use") ? messages.unread() : null,
                notifications.list());
    }
}
