-- XV (egasi qarori 08.12.2026 12:07) — ichki xavfsizlik tekshiruvi tuzatishlari.
--
-- XV-1: rollar matritsasini oʻzgartirish alohida kalit bilan — roles.edit (roles.view — faqat koʻrish).
--       Mavjud huquqlar saqlanadi: hozir roles.view bor har bir rolga roles.edit ham beriladi.
-- XV-3: tannarxni koʻrish — bitta kalit prices.cost. special.cost va invoices.costPrint shu kalitga koʻchiriladi
--       (kimda eski kalit boʻlsa — prices.cost beriladi), eski kalitlar oʻchiriladi.
-- XV-4: rol ruxsatlari versiyasi (ochiq sessiyalar keyingi soʻrovda yangilanadi) va mutlaq sessiya muddati (soat).

-- XV-1 ----------------------------------------------------------------------------------------------------------
INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('roles.edit', 'roles', 'Rollar va ruxsatlar: oʻzgartirish', 'admin', 'create', 'roles');

INSERT INTO role_permission (role_id, permission_key)
SELECT rp.role_id, 'roles.edit' FROM role_permission rp WHERE rp.permission_key = 'roles.view'
ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT d.role_id, 'roles.edit' FROM role_permission_default d WHERE d.permission_key = 'roles.view'
ON CONFLICT DO NOTHING;

-- XV-3 ----------------------------------------------------------------------------------------------------------
INSERT INTO role_permission (role_id, permission_key)
SELECT DISTINCT rp.role_id, 'prices.cost' FROM role_permission rp WHERE rp.permission_key IN ('special.cost', 'invoices.costPrint')
ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT DISTINCT d.role_id, 'prices.cost' FROM role_permission_default d WHERE d.permission_key IN ('special.cost', 'invoices.costPrint')
ON CONFLICT DO NOTHING;

DELETE FROM role_permission WHERE permission_key IN ('special.cost', 'invoices.costPrint');
DELETE FROM role_permission_default WHERE permission_key IN ('special.cost', 'invoices.costPrint');
DELETE FROM permission WHERE key IN ('special.cost', 'invoices.costPrint');

UPDATE permission SET description = 'Tannarxni koʻrish (barcha sahifalar, hujjatlar, hisobotlar va chop etish)'
WHERE key = 'prices.cost';

-- XV-4 ----------------------------------------------------------------------------------------------------------
ALTER TABLE role ADD COLUMN perm_version BIGINT NOT NULL DEFAULT 0;
COMMENT ON COLUMN role.perm_version IS 'XV-4: ruxsatlar yoki doira oʻzgarganda oshadi — ochiq sessiyalar keyingi soʻrovda yangilanadi';

INSERT INTO app_setting (key, value) VALUES ('sessionMaxHours', 12) ON CONFLICT (key) DO NOTHING;
