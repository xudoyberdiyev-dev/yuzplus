-- V1Y-3 (K3, egasi 15.12.2026): rahbar uchun Markirovka / Yigʻish / Haydovchi panellari kuzatuvi — faqat koʻrish.
-- Yangi kalit panels.monitor: Direktor, Bosh administrator, Filial rahbari (filial doirasi — serverda).
INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('panels.monitor', 'orders', 'Panellar kuzatuvi: markirovka, yigʻish va haydovchilar (faqat koʻrish)', 'sales', 'view', NULL);

INSERT INTO role_permission (role_id, permission_key)
SELECT id, 'panels.monitor' FROM role WHERE code IN ('DIRECTOR', 'ADMIN', 'BRANCH_MANAGER') ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT id, 'panels.monitor' FROM role WHERE system AND code IN ('DIRECTOR', 'ADMIN', 'BRANCH_MANAGER') ON CONFLICT DO NOTHING;

UPDATE role SET perm_version = perm_version + 1 WHERE code IN ('DIRECTOR', 'ADMIN', 'BRANCH_MANAGER');
