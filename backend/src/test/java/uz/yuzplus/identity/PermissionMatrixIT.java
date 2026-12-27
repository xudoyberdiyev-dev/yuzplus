package uz.yuzplus.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import uz.yuzplus.TestcontainersConfig;

/** 1.3: 136 ta ruxsat kaliti (132 + E7 orders.discount + settings.edit, settings.security + qm.cancelPosted; O6 salesZones.view, salesZones.edit; O8 qm.late = 139; O10 marking.owner, zcodes.view, zcodes.edit = 142; O10d invoices.view, invoices.send = 144; O12 messages.use, messages.broadcast = 146; O14 prices.reference = 147; O18 invoices.edit = 148; O15 kk.view, kk.create, kk.approve = 151; KT1 shortage.view, shortage.writeOff = 153; HD2 tripExpenses.view = 154; FT6 invoices.costPrint = 155; BG1 B1 stock.batchEdit = 156; ET labels.print = 157; XB6 branches.edit = 158; DP1 products.noBarcode = 159; OK salesZones.assign, clients.zoneOnly, kpi.view, kpi.plan = 163; V1Y-3 panels.monitor; XV-7 warehouses.edit = 173; egasi 16.12 opening.finance = 174; KOʻCH-2 migration.run = 175; TK-4 recall.manage = 176; TK-1 clients.lapsed = 177; TK-5 temp.log, temp.manage = 179; INT-0 integrations.manage = 180; V2-M1 assets.view, assets.manage = 182; TK-9 approvals.belowCost = 183; AI2-1 alerts.money = 184; SERT certificates.manage = 185) va 11 rolning standart matritsasi (T12-topshirish §7). */
@SpringBootTest
@Import(TestcontainersConfig.class)
class PermissionMatrixIT {

    @Autowired
    JdbcClient jdbc;

    private List<String> of(String role) {
        return jdbc.sql("""
                SELECT rp.permission_key FROM role_permission rp JOIN role r ON r.id = rp.role_id
                WHERE r.code = :c ORDER BY rp.permission_key""")
                .param("c", role)
                .query(String.class)
                .list();
    }

    @Test
    void catalogAndDefaults() {
        assertThat(jdbc.sql("SELECT count(*) FROM permission").query(Long.class).single()).isEqualTo(185);
        // Q12-4 (egasi 12.12.2026): pul tasdiqlari («top») — faqat Direktor va Bosh administrator; Filial rahbari koʻradi, nazoratchi
        assertThat(jdbc.sql("SELECT key FROM permission WHERE lock_kind = 'top' ORDER BY key").query(String.class).list())
                .containsExactly("alerts.money", "approvals.belowCost", "cash.approve", "cash.closeApprove", "hc.director", "inventory.director", "payments.ytApprove",
                        "shortage.writeOff");
        assertThat(of("DIRECTOR")).contains("cash.approve", "payments.ytApprove", "cash.supervise");
        assertThat(of("ADMIN")).contains("cash.approve", "payments.ytApprove", "shortage.writeOff", "hc.director", "inventory.director");
        assertThat(of("BRANCH_MANAGER")).contains("cash.view", "payments.view", "cash.supervise")
                .doesNotContain("cash.approve", "payments.ytApprove", "shortage.writeOff", "hc.director", "inventory.director");
        assertThat(jdbc.sql("""
                SELECT count(*) FROM role_permission rp JOIN role r ON r.id = rp.role_id JOIN permission p ON p.key = rp.permission_key
                WHERE p.lock_kind = 'top' AND r.code NOT IN ('DIRECTOR', 'ADMIN')""").query(Long.class).single()).isZero();
        // XV-1 (08.12): roles.edit — roles.view bor rollarga; XV-3: tannarx — bitta kalit prices.cost (special.cost, invoices.costPrint oʻchirildi)
        assertThat(of("DIRECTOR")).contains("roles.edit", "roles.view", "prices.cost");
        assertThat(of("ADMIN")).contains("roles.edit", "prices.cost");
        assertThat(of("BRANCH_MANAGER")).contains("prices.cost").doesNotContain("roles.edit");
        assertThat(of("ACCOUNTANT")).contains("prices.cost");
        assertThat(of("PURCHASER")).contains("prices.cost");
        assertThat(of("WAREHOUSE_MANAGER")).doesNotContain("prices.cost");
        assertThat(of("OPERATOR")).doesNotContain("prices.cost");
        assertThat(jdbc.sql("SELECT count(*) FROM permission WHERE key IN ('special.cost', 'invoices.costPrint')").query(Long.class).single())
                .isZero();
        // V1Y-3 (K3): panellar kuzatuvi — Direktor, Bosh admin, Filial rahbari; panel xodimlari va operatorda yoʻq
        assertThat(of("DIRECTOR")).contains("panels.monitor");
        assertThat(of("ADMIN")).contains("panels.monitor");
        assertThat(of("BRANCH_MANAGER")).contains("panels.monitor");
        assertThat(of("MARKER")).doesNotContain("panels.monitor");
        assertThat(of("PICKER")).doesNotContain("panels.monitor");
        assertThat(of("OPERATOR")).doesNotContain("panels.monitor");
        // TK-1 (21.12): «bu hafta olmagan» qoʻngʻiroq roʻyxati — Operator, Filial rahbari, Direktor, Bosh admin
        assertThat(of("OPERATOR")).contains("clients.lapsed");
        assertThat(of("BRANCH_MANAGER")).contains("clients.lapsed");
        assertThat(of("DIRECTOR")).contains("clients.lapsed");
        assertThat(of("ADMIN")).contains("clients.lapsed");
        assertThat(of("WAREHOUSE_MANAGER")).doesNotContain("clients.lapsed");
        // TK-5 (21.12): harorat jurnali — Ombor mudiri, Filial rahbari, Direktor, Bosh admin
        for (String r : new String[] {"WAREHOUSE_MANAGER", "BRANCH_MANAGER", "DIRECTOR", "ADMIN"}) {
            assertThat(of(r)).contains("temp.log", "temp.manage");
        }
        assertThat(of("OPERATOR")).doesNotContain("temp.log");
        // SERT (27.12): sertifikat yuklash/almashtirish — faqat Ombor mudiri, Bosh admin, Direktor
        assertThat(jdbc.sql("""
                SELECT r.code FROM role_permission rp JOIN role r ON r.id = rp.role_id
                WHERE rp.permission_key = 'certificates.manage' AND r.system ORDER BY r.code""").query(String.class).list())
                .containsExactly("ADMIN", "DIRECTOR", "WAREHOUSE_MANAGER");
        assertThat(of("PICKER")).doesNotContain("temp.log");
        // V2-M1 (23.12): Inventar — standart faqat Direktor va Bosh admin
        assertThat(of("DIRECTOR")).contains("assets.view", "assets.manage");
        assertThat(of("ADMIN")).contains("assets.view", "assets.manage");
        for (String r : new String[] {"BRANCH_MANAGER", "ACCOUNTANT", "OPERATOR", "WAREHOUSE_MANAGER"}) {
            assertThat(of(r)).doesNotContain("assets.view", "assets.manage");
        }
        // T8-4: Oʻrtacha sotuv — Xarid, Direktor, Admin, Filial rahbari
        assertThat(of("PURCHASER")).contains("avgsales.view");
        assertThat(of("BRANCH_MANAGER")).contains("avgsales.view");
        assertThat(of("OPERATOR")).doesNotContain("avgsales.view");
        // V5-3 (K2): boshlangʻich qoldiqni yakunlash — faqat Direktor
        assertThat(of("DIRECTOR")).contains("opening.lock");
        assertThat(of("ADMIN")).doesNotContain("opening.lock");
        // Egasi 16.12.2026: Ombor mudiri tovar BQ ni kiritadi; tasdiqlash, yakunlash va pul BQ — Direktorda
        assertThat(of("WAREHOUSE_MANAGER")).contains("opening.view", "opening.list", "opening.create", "opening.goods")
                .doesNotContain("opening.approve", "opening.lock", "opening.finance");
        assertThat(of("DIRECTOR")).contains("opening.finance");
        // TK-9 (23.12): tannarxdan past sotuv tasdigʻi — faqat Direktor va Bosh administrator
        assertThat(of("DIRECTOR")).contains("approvals.belowCost");
        assertThat(of("ADMIN")).contains("approvals.belowCost");
        assertThat(jdbc.sql("""
                SELECT count(*) FROM role_permission rp JOIN role r ON r.id = rp.role_id
                WHERE rp.permission_key = 'approvals.belowCost' AND r.code NOT IN ('DIRECTOR', 'ADMIN')""").query(Long.class).single()).isZero();
        // INT-0 (22.12): integratsiyalar (Asl Belgisi / Didox kalitlari) — faqat Direktor va Bosh administrator
        assertThat(of("DIRECTOR")).contains("integrations.manage");
        assertThat(of("ADMIN")).contains("integrations.manage");
        assertThat(jdbc.sql("""
                SELECT count(*) FROM role_permission rp JOIN role r ON r.id = rp.role_id
                WHERE rp.permission_key = 'integrations.manage' AND r.code NOT IN ('DIRECTOR', 'ADMIN')""").query(Long.class).single()).isZero();
        // KOʻCH-2 (19.12): koʻchish ustasi — standart faqat Direktor va Bosh administrator
        assertThat(of("DIRECTOR")).contains("migration.run");
        assertThat(of("ADMIN")).contains("migration.run");
        assertThat(jdbc.sql("""
                SELECT count(*) FROM role_permission rp JOIN role r ON r.id = rp.role_id
                WHERE rp.permission_key = 'migration.run' AND r.code NOT IN ('DIRECTOR', 'ADMIN')""").query(Long.class).single()).isZero();
        // V5-1 (DP2): dublikat kartalarni birlashtirish — Direktor, Bosh admin
        assertThat(of("DIRECTOR")).contains("products.merge");
        assertThat(of("ADMIN")).contains("products.merge");
        assertThat(of("BRANCH_MANAGER")).doesNotContain("products.merge");
        assertThat(of("DIRECTOR")).contains("prices.below", "approvals.director", "staff.edit").doesNotContain("marking.scan");
        assertThat(of("ADMIN")).contains("staff.edit", "roles.view").doesNotContain("prices.below", "approvals.director");
        assertThat(of("BRANCH_MANAGER")).contains("staff.view", "clients.terms", "approvals.branch").doesNotContain("staff.edit", "warehouses.view");
        assertThat(of("OPERATOR")).contains("orders.create", "clients.view", "qm.view", "qm.create").doesNotContain("prices.create", "clients.create");
        // EQ2 (egasi 30.11): referent narxlar, HC/QY, yetkazib beruvchilar, hisobotlar — operatorda yoʻq
        assertThat(of("OPERATOR")).doesNotContain("prices.reference", "suppliers.view", "reports.own", "reports.view", "reports.all",
                "hc.view", "hc.create", "qy.view", "qy.create");
        assertThat(of("PURCHASER")).contains("products.create", "prices.create", "suppliers.terms").doesNotContain("clients.create");
        assertThat(of("WAREHOUSE_MANAGER")).contains("receipt.accept", "special.whs").doesNotContain("receipt.post", "prices.cost");
        // XB6 (egasi 01.12): filial yozish — branches.edit, faqat Direktor/Admin; Ombor mudirida «Filiallar» yoʻq
        assertThat(of("DIRECTOR")).contains("branches.view", "branches.edit");
        assertThat(of("ADMIN")).contains("branches.view", "branches.edit");
        assertThat(of("WAREHOUSE_MANAGER")).doesNotContain("branches.view", "branches.edit");
        assertThat(of("BRANCH_MANAGER")).doesNotContain("branches.edit");
        // XV-7 (15.12): ombor yozish — warehouses.edit, warehouses.view bor rollarga (Direktor, Admin)
        assertThat(of("DIRECTOR")).contains("warehouses.view", "warehouses.edit");
        assertThat(of("ADMIN")).contains("warehouses.view", "warehouses.edit");
        // OP1 (egasi 01.12): Operatorda «Boshqa maʼlumotnomalar» yoʻq
        assertThat(of("OPERATOR")).doesNotContain("lookups.view").contains("clients.view");
        // DP1: shtrix-kodsiz — Direktor/Admin; OK: zona biriktirish, KPI — Direktor; operator cheklovi — standartda OPERATOR
        assertThat(of("DIRECTOR")).contains("products.noBarcode", "salesZones.assign", "kpi.view", "kpi.plan");
        assertThat(of("ADMIN")).contains("products.noBarcode").doesNotContain("salesZones.assign", "kpi.plan");
        assertThat(of("PURCHASER")).doesNotContain("products.noBarcode");
        assertThat(jdbc.sql("""
                SELECT r.code FROM role_permission_default d JOIN role r ON r.id = d.role_id
                WHERE d.permission_key = 'clients.zoneOnly' ORDER BY r.code""").query(String.class).list()).containsExactly("OPERATOR");
        assertThat(of("CASHIER")).contains("cash.create", "special.till", "cash.close").doesNotContain("cash.closeApprove");
        // Q12-3: kunni yopish tasdigʻi — faqat Direktor va Bosh admin; eski «farqni PIN bilan imzolash» kaliti oʻchirildi
        assertThat(of("DIRECTOR")).contains("cash.closeApprove");
        assertThat(of("ADMIN")).contains("cash.closeApprove");
        assertThat(of("BRANCH_MANAGER")).contains("cash.close").doesNotContain("cash.closeApprove");
        assertThat(jdbc.sql("SELECT count(*) FROM permission WHERE key = 'cash.closeDiff'").query(Long.class).single()).isZero();
        assertThat(of("ACCOUNTANT")).contains("receipt.post", "lookups.items", "invoices.view", "invoices.send").doesNotContain("stock.view");
        // Q12-2 (egasi 12.12.2026): Yigʻuvchi va Markirovkachida buyurtmalar roʻyxati yoʻq; Operatorda «Muddat nazorati»
        assertThat(of("MARKER")).containsExactlyInAnyOrder("marking.export", "marking.scan", "marking.view", "messages.use");
        assertThat(of("PICKER")).containsExactlyInAnyOrder("picking.do", "messages.use", "orders.hold");
        assertThat(of("OPERATOR")).contains("expiry.view");
        assertThat(of("CASHIER")).doesNotContain("products.view");
        assertThat(of("DRIVER")).containsExactlyInAnyOrder("trip.driver", "messages.use");
        // O12: rol/filialga yuborish — Direktor, Admin, Filial rahbari, Ombor mudiri
        assertThat(of("WAREHOUSE_MANAGER")).contains("messages.use", "messages.broadcast");
        assertThat(of("OPERATOR")).contains("messages.use").doesNotContain("messages.broadcast");
        // E5 (07.11): reys — faqat Ombor mudiri (Direktor/Admin — to'liq huquqli)
        assertThat(of("WAREHOUSE_MANAGER")).contains("shipments.trip");
        assertThat(of("DIRECTOR")).contains("shipments.trip");
        assertThat(of("OPERATOR")).doesNotContain("shipments.trip");
        assertThat(of("BRANCH_MANAGER")).doesNotContain("shipments.trip");
    }
}
