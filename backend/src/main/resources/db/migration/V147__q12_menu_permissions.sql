-- Q12-2 (egasi 12.12.2026, audit 04.12 §3 «menyu va ruxsat mos emas» — tavsiya qabul qilindi).
-- Olib tashlanadi: Yigʻuvchi va Markirovkachi — buyurtmalar roʻyxati (orders.view; oʻz panellari ishlaydi: navbat, yigʻish/markirovka,
-- ombor bosqichidagi buyurtma kartasi va ombor fakturasi — alohida ruxsat bilan, kodda). Kassir — mahsulotlar roʻyxati API
-- (GET /api/products endi faqat products.view; Kassirda yoʻq — kodda).
-- Qoʻshiladi: Operator → «Muddat nazorati» (expiry.view). Filial rahbari → «Monitor» va Filial rahbari / Ombor mudiri →
-- «Taʼminotchiga qaytarish» — ruxsatlari bor (orders.queue, qy.view), menyuda koʻrsatish — frontend.

DELETE FROM role_permission rp USING role r
WHERE r.id = rp.role_id AND r.code IN ('PICKER', 'MARKER') AND rp.permission_key = 'orders.view';
DELETE FROM role_permission_default rp USING role r
WHERE r.id = rp.role_id AND r.code IN ('PICKER', 'MARKER') AND rp.permission_key = 'orders.view';

INSERT INTO role_permission (role_id, permission_key) SELECT id, 'expiry.view' FROM role WHERE code = 'OPERATOR' ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key) SELECT id, 'expiry.view' FROM role WHERE code = 'OPERATOR'
ON CONFLICT DO NOTHING;

UPDATE role SET perm_version = perm_version + 1 WHERE code IN ('PICKER', 'MARKER', 'OPERATOR', 'CASHIER');
