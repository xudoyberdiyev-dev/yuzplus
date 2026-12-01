-- Faqat testlar: OK2 operator zona cheklovi (clients.zoneOnly) eski testlarda (barcha mijozlar bilan buyurtma) oʻchiriladi.
-- Cheklov va standart matritsa alohida sinaladi: OperatorKpiIT (nusxa rol bilan) va PermissionMatrixIT (role_permission_default).
DELETE FROM role_permission
WHERE permission_key = 'clients.zoneOnly' AND role_id IN (SELECT id FROM role WHERE code = 'OPERATOR');

-- DP1: testlar fiksturalari (SQL bilan) bir xil nomli mahsulotlarni qayta-qayta qoʻshadi (@RepeatedTest ham) —
-- bazadagi UNIQUE indeks testlarda olib tashlanadi; ilova darajasidagi taqiq (qulf bilan) ProductIT da sinaladi.
DROP INDEX IF EXISTS product_maker_norm_name_uniq;
