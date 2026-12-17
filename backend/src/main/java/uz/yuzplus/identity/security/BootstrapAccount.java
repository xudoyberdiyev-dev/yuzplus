package uz.yuzplus.identity.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.shared.tenant.PlatformSync;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * Birinchi ishga tushirish (SPEC 2): xodimlar yo'q bo'lsa, CEO hisobi env'dan yaratiladi
 * ({@code YUZPLUS_BOOTSTRAP_LOGIN}, {@code YUZPLUS_BOOTSTRAP_PASSWORD}). Birinchi kirishda parol almashtiriladi.
 * Parol kodda yoki repoda saqlanmaydi.
 */
@Component
class BootstrapAccount implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapAccount.class);

    private final EmployeeAccounts accounts;
    private final PlatformSync platform;
    private final PasswordEncoder encoder;
    private final String login;
    private final String password;
    private final TransactionTemplate tx;

    BootstrapAccount(
            EmployeeAccounts accounts,
            PlatformSync platform,
            PasswordEncoder encoder,
            @Value("${yuzplus.bootstrap.login:}") String login,
            @Value("${yuzplus.bootstrap.password:}") String password,
            TransactionTemplate tx) {
        this.tx = tx;
        this.accounts = accounts;
        this.platform = platform;
        this.encoder = encoder;
        this.login = login;
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments args) {
        // 1-kompaniya, imtiyozli blok (SA0-4): yangi hisob platformaga ham yoziladi — kompaniya rolida ruxsat yoʻq
        TenantContext.runElevated(Tenant.DEFAULT, () -> tx.executeWithoutResult(s -> create()));
    }

    private void create() {
        if (accounts.count() > 0) {
            return;
        }
        if (login.isBlank() || password.isBlank()) {
            log.warn("Xodimlar yo'q va YUZPLUS_BOOTSTRAP_LOGIN/YUZPLUS_BOOTSTRAP_PASSWORD berilmagan — tizimga kirib bo'lmaydi.");
            return;
        }
        long id = accounts.create(AuthService.normalizeLogin(login), "CEO", accounts.roleId("DIRECTOR"), encoder.encode(password));
        platform.syncCompanyOne(); // SA0-2: «100+ ID» hisobi ham darhol
        log.info("Boshlang'ich CEO hisobi yaratildi (id={}). Birinchi kirishda parol almashtiriladi.", id);
    }
}
