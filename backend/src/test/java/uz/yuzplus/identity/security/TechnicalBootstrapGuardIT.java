package uz.yuzplus.identity.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.tenant.PlatformSync;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * TOP-TOZA START: texnik 1-kompaniyada super admin hisobini env’dan yaratish himoyasi. Ishga tushishdagi zaif parol bilan hisob
 * yaratilmaydi; yaroqsiz/tizim logini, Egasi loginiga mos kelmasligi, qisqa parol — ham. Toʻgʻri qiymatlar bilan bitta hisob
 * yaratiladi, takror ishga tushishda ikkinchisi yoʻq. Alohida kontekst — toza baza.
 */
@SpringBootTest(properties = {
    "yuzplus.tenant.db-roles=true",
    "yuzplus.tenant.require-isolation=true",
    "yuzplus.tenant.technical-company-one=true",
    "yuzplus.platform.owner-login=sa-bg-egasi",
    "yuzplus.platform.secret-key=sinov-kaliti-2026",
    "yuzplus.bootstrap.login=sa-bg-egasi",
    "yuzplus.bootstrap.password=qwerty123456"})
@Import(TestcontainersConfig.class)
class TechnicalBootstrapGuardIT {

    @Autowired
    EmployeeAccounts accounts;

    @Autowired
    PlatformSync platform;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    JdbcClient jdbc;

    @Test
    void onlyValidBootstrapCreatesSingleOwner() {
        // ishga tushishda: parol sizdirilganlar roʻyxatida — hisob yaratilmadi
        assertThat(admins()).isZero();
        assertThat(account("sa-bg-egasi")).isZero();

        run("Sa Bg", "Kuchli-parol-2026", "sa bg"); // format
        run("direktor5", "Kuchli-parol-2026", "direktor5"); // tizim logini
        run("support-1", "Kuchli-parol-2026", "support-1");
        run("sa-bg-boshqa", "Kuchli-parol-2026", "sa-bg-egasi"); // Egasi logini emas
        run("sa-bg-egasi", "Qisqa-1", "sa-bg-egasi"); // qisqa
        run("sa-bg-egasi", "sa-bg-egasi", "sa-bg-egasi"); // login bilan bir xil
        run("sa-bg-egasi", "", "sa-bg-egasi");
        assertThat(admins()).isZero();
        assertThat(TenantContext.callPlatform(() -> jdbc.sql("SELECT count(*) FROM platform.account").query(Long.class).single())).isZero();

        run("SA-BG-Egasi", "Kuchli-parol-2026", "sa-bg-egasi");
        run("sa-bg-egasi", "Boshqa-kuchli-2026", "sa-bg-egasi"); // ikkinchi ishga tushish — hech narsa
        run("sa-bg-ikkinchi", "Kuchli-parol-2026", "sa-bg-ikkinchi"); // super admin allaqachon bor
        assertThat(admins()).isEqualTo(1);
        assertThat(account("sa-bg-egasi")).isEqualTo(1);
        assertThat(account("sa-bg-ikkinchi")).isZero();
        String hash = TenantContext.callPlatform(() -> jdbc.sql("SELECT password_hash FROM platform.account WHERE login = 'sa-bg-egasi'")
                .query(String.class).single());
        assertThat(encoder.matches("Kuchli-parol-2026", hash)).isTrue();
        assertThat(TenantContext.callPlatform(() -> jdbc.sql("SELECT count(*) FROM platform.membership").query(Long.class).single())).isZero();
        assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("SELECT count(*) FROM employee").query(Long.class).single())).isZero();
    }

    private void run(String login, String password, String owner) {
        new BootstrapAccount(accounts, platform, encoder, login, password, tx, jdbc, owner).run(null);
    }

    private long admins() {
        return TenantContext.callPlatform(() -> jdbc.sql("SELECT count(*) FROM platform.platform_admin").query(Long.class).single());
    }

    private long account(String login) {
        return TenantContext.callPlatform(() -> jdbc.sql("SELECT count(*) FROM platform.account WHERE login = :l").param("l", login)
                .query(Long.class).single());
    }
}
