-- EQ2 (egasi 30.11.2026): OPERATOR roli uchun «Referent narxlar», «Qaytarish va hisobdan chiqarish»
-- (hisobdan chiqarish HC, yetkazib beruvchiga qaytarish QY), «Yetkazib beruvchilar» va «Hisobotlar» olib tashlanadi.
-- Mijoz qaytarishi (qm.*) — tegilmaydi. Operator bosh sahifasi endi orders.create bilan ochiladi (reports.own shart emas).
DELETE FROM role_permission
WHERE role_id IN (SELECT id FROM role WHERE code = 'OPERATOR')
  AND (permission_key IN ('prices.reference', 'suppliers.view')
       OR permission_key LIKE 'reports.%'
       OR permission_key LIKE 'hc.%'
       OR permission_key LIKE 'qy.%');

DELETE FROM role_permission_default
WHERE role_id IN (SELECT id FROM role WHERE code = 'OPERATOR')
  AND (permission_key IN ('prices.reference', 'suppliers.view')
       OR permission_key LIKE 'reports.%'
       OR permission_key LIKE 'hc.%'
       OR permission_key LIKE 'qy.%');
