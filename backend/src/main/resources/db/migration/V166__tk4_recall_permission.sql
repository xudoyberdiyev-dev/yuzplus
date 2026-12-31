-- TK-4 (egasi 21.12.2026 00:10 tasdiqladi): seriyani qaytarib olish (rekolkatsiya). 1-qism — seriya izi (faqat oʻqish).
-- Ruxsat: Direktor, Bosh administrator, Ombor mudiri, Filial rahbari (filial filtri serverda). Sahifa — «Muddat nazorati» yonida.
INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('recall.manage', 'expiry', 'Seriyani qaytarib olish: seriya izi va rekolkatsiya', 'wh', 'special', 'expiry');

INSERT INTO role_permission (role_id, permission_key)
SELECT id, 'recall.manage' FROM role WHERE code IN ('DIRECTOR', 'ADMIN', 'WAREHOUSE_MANAGER', 'BRANCH_MANAGER') ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT id, 'recall.manage' FROM role WHERE code IN ('DIRECTOR', 'ADMIN', 'WAREHOUSE_MANAGER', 'BRANCH_MANAGER') ON CONFLICT DO NOTHING;

UPDATE role SET perm_version = perm_version + 1
WHERE id IN (SELECT role_id FROM role_permission WHERE permission_key = 'recall.manage');
