-- SA1-1: platforma xodimlari rollari (design/superadmin «Xodimlar va rollar»): Egasi, Qoʻllab-quvvatlash, Sotuv, Buxgalter.
-- Ruxsatlar matritsasi kodda (PlatformRole) — bazada faqat rol. Mavjud yozuvlar — OWNER (oʻzgarmaydi).
ALTER TABLE platform.platform_admin DROP CONSTRAINT platform_admin_role_check;
ALTER TABLE platform.platform_admin ADD CONSTRAINT platform_admin_role_check
    CHECK (role IN ('OWNER', 'SUPPORT', 'SALES', 'ACCOUNTANT'));
