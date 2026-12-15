-- XV-7 (egasi tasdiqladi, V1Y-4 15.12.2026): ombor va zonalarni yaratish/tahrirlash/faolsizlantirish endi alohida
-- `warehouses.edit` kaliti bilan (avval «koʻrish» kaliti warehouses.view bilan yozilardi). Filial qismi — XB6 (V128).
-- Mavjud huquqlar saqlanadi: hozir warehouses.view bor har bir rolga warehouses.edit ham beriladi (V140 naqshi).
INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('warehouses.edit', 'warehouses', 'Omborlar va zonalar: qoʻshish va tahrirlash', 'admin', 'create', 'warehouses');

INSERT INTO role_permission (role_id, permission_key)
SELECT rp.role_id, 'warehouses.edit' FROM role_permission rp WHERE rp.permission_key = 'warehouses.view'
ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT d.role_id, 'warehouses.edit' FROM role_permission_default d WHERE d.permission_key = 'warehouses.view'
ON CONFLICT DO NOTHING;

-- XV-4: ruxsatlar oʻzgargan rollarning ochiq sessiyalari keyingi soʻrovda yangilanadi.
UPDATE role SET perm_version = perm_version + 1
WHERE id IN (SELECT role_id FROM role_permission WHERE permission_key = 'warehouses.edit');
