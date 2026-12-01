-- Faqat testlar: OK2 operator zona cheklovi (clients.zoneOnly) eski testlarda (barcha mijozlar bilan buyurtma) oʻchiriladi.
-- Cheklov va standart matritsa alohida sinaladi: OperatorKpiIT (nusxa rol bilan) va PermissionMatrixIT (role_permission_default).
DELETE FROM role_permission
WHERE permission_key = 'clients.zoneOnly' AND role_id IN (SELECT id FROM role WHERE code = 'OPERATOR');
