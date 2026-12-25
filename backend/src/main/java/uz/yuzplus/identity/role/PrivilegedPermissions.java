package uz.yuzplus.identity.role;

import java.util.Set;

/**
 * XV-1/XV-2: imtiyozli ruxsat kalitlari — bitta taʼrif. Rol matritsasida yangi berish ({@link Roles}), xodimga rol berish va
 * kirish maʼlumotini tiklash ({@code Employees}) shu bilan tekshiriladi: beruvchida shu kalit boʻlishi shart (Direktordan tashqari).
 */
public final class PrivilegedPermissions {

    private PrivilegedPermissions() {}

    /** Nomidan qatʼi nazar imtiyozli kalitlar (rollar, xodimlar tahriri, sozlamalar, tannarx). */
    public static final Set<String> SENSITIVE =
            Set.of("roles.view", "roles.edit", "staff.edit", "settings.edit", "settings.security", "prices.cost");

    /**
     * {@code permission} jadvali taxallusi {@code p} uchun SQL sharti; {@code :sensitive} parametri — {@link #SENSITIVE}.
     * Imtiyozli: nozik kalitlar, «faqat Direktor»/«top» kalitlar, tasdiqlash amallari, «Boshqaruv» va «Maxsus» guruhlari,
     * «Pul» guruhidagi koʻrishdan boshqa amallar. «excl» (doirani toraytiruvchi: oʻz ombori/kassasi, markirovka) — kirmaydi.
     */
    public static final String CONDITION = """
            (p.lock_kind IS DISTINCT FROM 'excl' AND (p.key IN (:sensitive) OR p.lock_kind IN ('dir', 'top') OR p.kind = 'approve'
                OR p.grp IN ('admin', 'special') OR (p.grp = 'money' AND p.kind <> 'view')))""";
}
