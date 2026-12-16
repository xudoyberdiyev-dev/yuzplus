-- Egasi qarori 16.12.2026 20:03: «Ombor mudiriga ham Boshlangʻich qoldiq ruxsatini ber».
-- 1) Pul BQ (qarz, kassa, bank) alohida `opening.finance` kaliti bilan; mavjud huquqlar saqlanadi —
--    hozir opening.create bor har bir rolga opening.finance ham beriladi (V154 naqshi).
INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('opening.finance', 'opening', 'Boshlangʻich qoldiq: qarz, kassa va bank qoldigʻi', 'wh', 'create', 'opening');

INSERT INTO role_permission (role_id, permission_key)
SELECT rp.role_id, 'opening.finance' FROM role_permission rp WHERE rp.permission_key = 'opening.create'
ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT d.role_id, 'opening.finance' FROM role_permission_default d WHERE d.permission_key = 'opening.create'
ON CONFLICT DO NOTHING;

-- 2) Ombor mudiri: tovar BQ ni koʻrish, yaratish va import qilish. Tasdiqlash (opening.approve),
--    yakunlash (opening.lock) va pul BQ (opening.finance) — Direktorda qoladi.
INSERT INTO role_permission (role_id, permission_key)
SELECT r.id, k.key FROM role r
CROSS JOIN (VALUES ('opening.view'), ('opening.list'), ('opening.create'), ('opening.goods')) AS k(key)
WHERE r.code = 'WAREHOUSE_MANAGER'
ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT r.id, k.key FROM role r
CROSS JOIN (VALUES ('opening.view'), ('opening.list'), ('opening.create'), ('opening.goods')) AS k(key)
WHERE r.system AND r.code = 'WAREHOUSE_MANAGER'
ON CONFLICT DO NOTHING;

-- XV-4: ruxsatlari oʻzgargan rollarning ochiq sessiyalari keyingi soʻrovda yangilanadi.
UPDATE role SET perm_version = perm_version + 1
WHERE code = 'WAREHOUSE_MANAGER'
   OR id IN (SELECT role_id FROM role_permission WHERE permission_key = 'opening.finance');
