package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.numbering.DocumentPrefix;
import uz.yuzplus.shared.numbering.DocumentSequenceService;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * SA0-6 (yuklama sinovi): uch kompaniya (1-kompaniya + ikkita yangi) bir vaqtda, baza rollari yoqilgan — hujjat raqamlari
 * (alohida hovuz), tranzaksiyadagi yozish/oʻqish va baza roli har oqimda faqat oʻz kompaniyasiniki; raqamlar har kompaniyada
 * alohida va takrorlanmaydi; bir kompaniyaning yozuvi boshqasida koʻrinmaydi.
 */
@SpringBootTest(properties = "yuzplus.tenant.db-roles=true")
@Import(TestcontainersConfig.class)
class TenantLoadIT {

    private static final int THREADS_PER_COMPANY = 4;
    private static final int ROUNDS = 40;

    @Autowired
    CompanyProvisioner provisioner;

    @Autowired
    DocumentSequenceService sequences;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    Tenants tenants;

    @Test
    void threeCompaniesInParallelStayApart() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        CompanyProvisioner.Created b = provisioner.create("Yuklama B " + tag, null, CompanyProvisioner.Industry.PHARMA, "B Direktor", null);
        CompanyProvisioner.Created c = provisioner.create("Yuklama C " + tag, null, CompanyProvisioner.Industry.PHARMA, "C Direktor", null);
        List<Tenant> companies = List.of(Tenant.DEFAULT, new Tenant(b.companyId(), b.schema()), new Tenant(c.companyId(), c.schema()));
        String branch = "Y" + (char) ('A' + Math.floorMod(tag.hashCode(), 26)) + (char) ('A' + Math.floorMod(tag.hashCode() / 26, 26));
        try {
            Map<Tenant, List<Long>> numbers = new HashMap<>();
            companies.forEach(t -> numbers.put(t, Collections.synchronizedList(new ArrayList<>())));
            List<Callable<Void>> tasks = new ArrayList<>();
            for (Tenant t : companies) {
                for (int w = 0; w < THREADS_PER_COMPANY; w++) {
                    int worker = w;
                    tasks.add(() -> TenantContext.callAs(t, () -> {
                        for (int i = 0; i < ROUNDS; i++) {
                            numbers.get(t).add(sequences.next(DocumentPrefix.BY, branch).sequence());
                            String marker = "yk_" + tag + "_" + t.companyId() + "_" + worker + "_" + i;
                            String got = tx.execute(s -> {
                                jdbc.sql("INSERT INTO company_feature (key, enabled) VALUES (:k, true)").param("k", marker).update();
                                return jdbc.sql("SELECT current_user || ':' || current_schema() FROM company_feature WHERE key = :k")
                                        .param("k", marker).query(String.class).single();
                            });
                            assertThat(got).isEqualTo(t.dbRole() + ":" + t.schema());
                        }
                        return null;
                    }));
                }
            }
            ExecutorService pool = Executors.newFixedThreadPool(companies.size() * THREADS_PER_COMPANY);
            try {
                for (Future<Void> f : pool.invokeAll(tasks)) {
                    f.get();
                }
            } finally {
                pool.shutdownNow();
            }

            int perCompany = THREADS_PER_COMPANY * ROUNDS;
            for (Tenant t : companies) {
                Set<Long> unique = new HashSet<>(numbers.get(t));
                assertThat(unique).as("raqamlar %s", t.schema()).hasSize(perCompany);
                // har kompaniyada oʻz hisoblagichi: yangi filial kodi — 1 dan uzluksiz
                assertThat(Collections.max(unique)).as("oxirgi raqam %s", t.schema()).isEqualTo(perCompany);
                long own = TenantContext.callAs(t, () -> jdbc.sql("SELECT count(*) FROM company_feature WHERE key LIKE :p")
                        .param("p", "yk\\_" + tag + "\\_%").query(Long.class).single());
                assertThat(own).as("faqat oʻz yozuvlari %s", t.schema()).isEqualTo(perCompany);
            }
        } finally {
            TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("DELETE FROM company_feature WHERE key LIKE :p").param("p", "yk\\_" + tag + "\\_%").update());
            TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("DELETE FROM document_sequence WHERE branch_code = :b").param("b", branch).update());
            for (CompanyProvisioner.Created x : List.of(b, c)) {
                TenantContext.runPlatform(() -> {
                    jdbc.sql("DELETE FROM platform.membership WHERE company_id = :c").param("c", x.companyId()).update();
                    jdbc.sql("DELETE FROM platform.company WHERE id = :c").param("c", x.companyId()).update();
                    jdbc.sql("DROP SCHEMA " + x.schema() + " CASCADE").update();
                });
            }
            tenants.invalidate();
        }
    }
}
