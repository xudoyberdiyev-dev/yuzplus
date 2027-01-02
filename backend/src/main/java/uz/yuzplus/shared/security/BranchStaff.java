package uz.yuzplus.shared.security;

/**
 * «Barcha filiallar» xodimi — tanlov, tayinlash va tasdiq xabari oluvchilar uchun SQL sharti: Direktor bergan belgi, faol rolning
 * doirasi «all» yoki Direktor / Bosh administrator. Kirishdagi {@code YuzplusPrincipal.allBranches} (EmployeeAccounts,
 * SessionPermStamp) undan farq qiladi: u rol faolligini tekshirmaydi, bu esa alohida qaror. Bir kompaniyada bir nechta firma (har biri filial) boʻlganda ularning umumiy
 * xodimlari har filial tanlovida chiqadi; boshqa filialga bogʻlangan oddiy xodim chiqmaydi.
 * <p>Rol doirasi «all» faqat rol faol boʻlsa ({@code r.active}) hisobga olinadi — nofaol rolga bogʻlangan xodim shu yoʻl bilan
 * boshqa filial tanlovida chiqmaydi (Direktor / Bosh administrator — tizim roli, doim faol).
 * <p>Soʻrovda {@code e} — {@code employee}, {@code r} — {@code role} (JOIN qilingan) boʻlishi shart.
 */
public final class BranchStaff {

    /** {@code (e.branch_id = :b OR } {@link #ALL}{@code )} koʻrinishida ishlatiladi. */
    public static final String ALL = "(e.all_branches OR (r.scope = 'all' AND r.active) OR r.code IN ('DIRECTOR', 'ADMIN'))";

    /** Matn ichidagi {@code {ALL_BRANCHES}} belgisini {@link #ALL} bilan almashtiradi (text block ichida qulay). */
    public static String sql(String text) {
        return text.replace("{ALL_BRANCHES}", ALL);
    }

    private BranchStaff() {}
}
