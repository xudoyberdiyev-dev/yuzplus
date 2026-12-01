-- XB6 (egasi 01.12.2026 17:27): filial qo'shish/tahrirlash/faolsizlantirish endi alohida `branches.edit` ruxsati bilan
-- (avval «koʻrish» kaliti — XV-7). Standart: Direktor va Admin.
INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('branches.edit', 'branches', 'Filiallar: qoʻshish va tahrirlash', 'admin', 'create', 'branches');

INSERT INTO role_permission (role_id, permission_key)
SELECT r.id, 'branches.edit' FROM role r WHERE r.code IN ('DIRECTOR', 'ADMIN');
INSERT INTO role_permission_default (role_id, permission_key)
SELECT r.id, 'branches.edit' FROM role r WHERE r.system AND r.code IN ('DIRECTOR', 'ADMIN');

-- Egasi aniq soʻradi: Ombor mudiridan «Filiallar» boʻlimi olib tashlanadi (rol ruxsati; boshqa rollarga tegilmaydi).
DELETE FROM role_permission
WHERE role_id IN (SELECT id FROM role WHERE code = 'WAREHOUSE_MANAGER') AND permission_key = 'branches.view';
DELETE FROM role_permission_default
WHERE role_id IN (SELECT id FROM role WHERE code = 'WAREHOUSE_MANAGER') AND permission_key = 'branches.view';
