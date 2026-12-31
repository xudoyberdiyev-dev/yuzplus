package uz.yuzplus.identity.auth;

import java.util.List;
import org.springframework.stereotype.Component;
import uz.yuzplus.identity.role.Roles;
import uz.yuzplus.identity.security.YuzplusPrincipal;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.tenant.PlatformDirectory;
import uz.yuzplus.shared.tenant.TenantContext;

/** {@link MeResponse} ni yigʻish: rol bosh sahifasi, kompaniya kalitlari, joriy kompaniya va aʼzoliklar soni (SA0-3). */
@Component
class MeFactory {

    private final Roles roles;
    private final Features features;
    private final PlatformDirectory directory;

    MeFactory(Roles roles, Features features, PlatformDirectory directory) {
        this.roles = roles;
        this.features = features;
        this.directory = directory;
    }

    MeResponse of(YuzplusPrincipal p) {
        long current = TenantContext.effective().companyId();
        List<PlatformDirectory.Membership> all = directory.memberships(p.login());
        MeResponse.CompanyRef company = all.stream().filter(m -> m.tenant().companyId() == current).findFirst()
                .map(m -> new MeResponse.CompanyRef(m.tenant().companyId(), m.companyName()))
                .orElse(null);
        return MeResponse.of(p, roles.home(p.roleCode()), features.enabledKeys(), features.enabledModules(), features.term(), company,
                all.size());
    }
}
