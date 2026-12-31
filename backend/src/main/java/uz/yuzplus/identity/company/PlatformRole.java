package uz.yuzplus.identity.company;

import java.util.Set;

/**
 * SA1-1: platforma xodimi roli va ruxsatlari — dizayn matritsasi (design/superadmin «Xodimlar va rollar», docs/v2/SA1-reja.md).
 * Matritsa kodda qatʼiy, UI’da tahrirlanmaydi. «Egasi ruxsati bilan» (kompaniya nomidan tahrirlash) — SA5 da alohida.
 */
enum PlatformRole {
    OWNER(Set.of(Perm.values())),
    SUPPORT(Set.of(Perm.HOME_VIEW, Perm.COMPANIES_VIEW, Perm.IMPERSONATE_VIEW, Perm.SUPPORT_WORK, Perm.SUPPORT_ASSIGN,
            Perm.SYSTEM_HEALTH)),
    SALES(Set.of(Perm.HOME_VIEW, Perm.HOME_FINANCE, Perm.COMPANIES_VIEW, Perm.COMPANIES_EXPORT, Perm.COMPANIES_CREATE,
            Perm.COMPANIES_TARIFF, Perm.COMPANIES_TRIAL, Perm.COMPANIES_MODULES, Perm.IMPERSONATE_VIEW, Perm.TARIFFS_VIEW,
            Perm.BILLING_VIEW, Perm.SUPPORT_WORK)),
    ACCOUNTANT(Set.of(Perm.HOME_VIEW, Perm.HOME_FINANCE, Perm.COMPANIES_VIEW, Perm.COMPANIES_EXPORT, Perm.COMPANIES_SUSPEND,
            Perm.IMPERSONATE_VIEW, Perm.TARIFFS_VIEW, Perm.BILLING_VIEW, Perm.BILLING_MANAGE, Perm.SUPPORT_WORK));

    /** Ruxsat kaliti — {@code @platformAdmins.can('companies.create')}. */
    enum Perm {
        HOME_VIEW("home.view"),
        HOME_FINANCE("home.finance"),
        COMPANIES_VIEW("companies.view"),
        COMPANIES_EXPORT("companies.export"),
        COMPANIES_CREATE("companies.create"),
        COMPANIES_TARIFF("companies.tariff"),
        COMPANIES_TRIAL("companies.trial"),
        COMPANIES_SUSPEND("companies.suspend"),
        COMPANIES_MODULES("companies.modules"),
        IMPERSONATE_VIEW("impersonate.view"),
        TARIFFS_VIEW("tariffs.view"),
        TARIFFS_EDIT("tariffs.edit"),
        BILLING_VIEW("billing.view"),
        BILLING_MANAGE("billing.manage"),
        SUPPORT_WORK("support.work"),
        SUPPORT_ASSIGN("support.assign"),
        SYSTEM_HEALTH("system.health"),
        AUDIT_VIEW("audit.view"),
        STAFF_MANAGE("staff.manage"),
        SETTINGS_MANAGE("settings.manage");

        final String key;

        Perm(String key) {
            this.key = key;
        }
    }

    private final Set<Perm> perms;

    PlatformRole(Set<Perm> perms) {
        this.perms = perms;
    }

    /** Ruxsat kalitlari (alifbo tartibida) — menyu va tugmalarni koʻrsatish uchun (tekshiruv baribir serverda). */
    java.util.List<String> keys() {
        return perms.stream().map(p -> p.key).sorted().toList();
    }

    /** Nomaʼlum kalit — false (xato yozilgan ruxsat hech kimga ochilmaydi). */
    boolean allows(String key) {
        for (Perm p : perms) {
            if (p.key.equals(key)) {
                return true;
            }
        }
        return false;
    }
}
