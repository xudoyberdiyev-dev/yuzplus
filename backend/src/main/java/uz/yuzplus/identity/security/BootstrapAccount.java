package uz.yuzplus.identity.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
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
 *
 * <p>TOP-TOZA START (P28): 1-kompaniya texnik boʻlsa (toza baza, qatʼiy rejim) — {@code public} da xodim YARATILMAYDI; xuddi shu
 * env’dan faqat super admin (Egasi) «100+ ID» hisobi yaratiladi — login {@code YUZPLUS_PLATFORM_OWNER_LOGIN} bilan bir xil boʻlishi
 * shart, faqat platformada hali birorta super admin yoʻq boʻlsa. Bu hisob hech bir kompaniyaga aʼzo emas (ERP’ga kira olmaydi);
 * kompaniyalar {@code /admin} → «Yangi kompaniya» orqali ochiladi.
 */
@Component
class BootstrapAccount implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapAccount.class);

    /** Tizim yaratadigan loginlar (yangi kompaniya Direktori, qoʻllab-quvvatlash) — super admin hisobiga berilmaydi. */
    private static final java.util.regex.Pattern SYSTEM_LOGIN = java.util.regex.Pattern.compile("^(direktor[0-9]+|support-.*)$");

    private final EmployeeAccounts accounts;
    private final PlatformSync platform;
    private final PasswordEncoder encoder;
    private final String login;
    private final String password;
    private final TransactionTemplate tx;
    private final JdbcClient jdbc;
    private final String ownerLogin;

    BootstrapAccount(
            EmployeeAccounts accounts,
            PlatformSync platform,
            PasswordEncoder encoder,
            @Value("${yuzplus.bootstrap.login:}") String login,
            @Value("${yuzplus.bootstrap.password:}") String password,
            TransactionTemplate tx,
            JdbcClient jdbc,
            @Value("${yuzplus.platform.owner-login:}") String ownerLogin) {
        this.tx = tx;
        this.jdbc = jdbc;
        this.ownerLogin = ownerLogin == null ? "" : ownerLogin.strip().toLowerCase(java.util.Locale.ROOT);
        this.accounts = accounts;
        this.platform = platform;
        this.encoder = encoder;
        this.login = login;
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments args) {
        boolean technical = TenantContext.callPlatform(() -> jdbc.sql(
                        "SELECT EXISTS (SELECT 1 FROM platform.company WHERE id = :c AND technical)")
                .param("c", Tenant.DEFAULT.companyId()).query(Boolean.class).single());
        if (technical) {
            TenantContext.runPlatform(() -> tx.executeWithoutResult(s -> createPlatformOwner()));
            return;
        }
        // 1-kompaniya, imtiyozli blok (SA0-4): yangi hisob platformaga ham yoziladi — kompaniya rolida ruxsat yoʻq
        TenantContext.runElevated(Tenant.DEFAULT, () -> tx.executeWithoutResult(s -> create()));
    }

    /** Texnik 1-kompaniya: faqat super admin hisobi (kompaniya aʼzoligisiz); takror ishga tushishda hech narsa qilmaydi. */
    private void createPlatformOwner() {
        if (login.isBlank() || password.isBlank()) {
            log.warn("1-kompaniya texnik: YUZPLUS_BOOTSTRAP_LOGIN/YUZPLUS_BOOTSTRAP_PASSWORD berilmagan — super admin hisobi yaratilmadi.");
            return;
        }
        String l = AuthService.normalizeLogin(login);
        if (!AuthService.LOGIN_FORMAT.matcher(l).matches() || SYSTEM_LOGIN.matcher(l).matches()) {
            log.warn("1-kompaniya texnik: YUZPLUS_BOOTSTRAP_LOGIN yaroqsiz (3–64 belgi: a-z, 0-9, «.», «_», «-»; tizim loginlari emas) — "
                    + "super admin hisobi yaratilmadi.");
            return;
        }
        if (ownerLogin.isEmpty() || !ownerLogin.equals(l)) {
            log.warn("1-kompaniya texnik: YUZPLUS_BOOTSTRAP_LOGIN va YUZPLUS_PLATFORM_OWNER_LOGIN bir xil emas — super admin hisobi yaratilmadi.");
            return;
        }
        if (password.length() < PasswordPolicy.PLATFORM_MIN || password.length() > 128 || PasswordPolicy.isWeak(password, l)) {
            log.warn("1-kompaniya texnik: YUZPLUS_BOOTSTRAP_PASSWORD parol siyosatiga mos emas (kamida {} belgi, oson topiladigan emas) — "
                    + "super admin hisobi yaratilmadi.", PasswordPolicy.PLATFORM_MIN);
            return;
        }
        // jadval qulfi: bir vaqtda ishga tushgan ikki nusxa ikkita hisob yaratmasin
        jdbc.sql("LOCK TABLE platform.platform_admin IN SHARE ROW EXCLUSIVE MODE").update();
        boolean exists = jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM platform.platform_admin)
                    OR EXISTS (SELECT 1 FROM platform.account WHERE login = :l)""").param("l", l).query(Boolean.class).single();
        if (exists) {
            return;
        }
        // parolni almashtirish ERP’da (kompaniya ichida) — texnik rejimda u yoʻq, shuning uchun env paroli darhol amalda (2FA ulanadi)
        long id = jdbc.sql("""
                INSERT INTO platform.account (login, password_hash, must_change_password) VALUES (:l, :h, false) RETURNING id""")
                .param("l", l).param("h", encoder.encode(password)).query(Long.class).single();
        jdbc.sql("INSERT INTO platform.reserved_login (login) VALUES (:l) ON CONFLICT (login) DO NOTHING").param("l", l).update();
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'OWNER')").param("a", id).update();
        log.info("1-kompaniya texnik: super admin hisobi yaratildi (hisob {}); xodim yaratilmadi.", id);
        log.warn("YUZPLUS_BOOTSTRAP_PASSWORD ni env’dan olib tashlang: u endi kerak emas. Parolni /admin → profil → «Parolni almashtirish» "
                + "orqali yangilang.");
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
