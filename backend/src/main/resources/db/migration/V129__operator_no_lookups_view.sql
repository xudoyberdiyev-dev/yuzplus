-- OP1 (egasi 01.12.2026 14:25): Operator menyusidan «Boshqa maʼlumotnomalar» (/dictionaries) olib tashlanadi.
-- Buyurtma/mijoz kartalaridagi tanlash roʻyxatlari clients.view / products.view bilan ishlaydi (DictionaryController GET).
DELETE FROM role_permission
WHERE role_id IN (SELECT id FROM role WHERE code = 'OPERATOR') AND permission_key = 'lookups.view';
DELETE FROM role_permission_default
WHERE role_id IN (SELECT id FROM role WHERE code = 'OPERATOR') AND permission_key = 'lookups.view';
