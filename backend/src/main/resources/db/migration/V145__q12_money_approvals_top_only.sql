-- Q12-4 (egasi 12.12.2026 11:33): pulga oid HAMMA tasdiq — faqat Direktor va Bosh administrator.
--
-- 1) Yangi qulf turi «top»: kalit faqat DIRECTOR va ADMIN rollarida boʻladi (rollar matritsasi boshqa rolga bermaydi).
-- 2) Pul tasdigʻi kalitlari «top»: cash.approve (kassa/bank chiqimi tasdigʻi), payments.ytApprove (taʼminotchiga toʻlov tasdigʻi),
--    shortage.writeOff (kamomadni hisobdan chiqarish), hc.director, inventory.director (yuqori summali hisobdan chiqarish /
--    inventarizatsiya kamomadi — allaqachon Direktor va Bosh admin). Boshqa rollardan (Filial rahbari va nusxa rollar) olib tashlanadi —
--    Filial rahbari pul hujjatlarini KOʻRADI (cash.view, payments.view), lekin tasdiqlamaydi.
-- 3) cash.approve ilgari «nazoratchi» maʼnosida ham ishlatilgan (biriktirilgan kassirning kassasida ishlash, barcha kassalarni koʻrish).
--    Bu tasdiq emas — yangi kalit cash.supervise ga koʻchiriladi: hozir cash.approve bor har bir rolga beriladi (Filial rahbari
--    nazoratchiligini saqlaydi).
-- Navbatdagi (tasdiq kutayotgan) eski hujjatlar oʻz holatida qoladi — endi ularni faqat Direktor/Bosh admin roʻyxatida koʻradi.

ALTER TABLE permission DROP CONSTRAINT IF EXISTS permission_lock_kind_check;
ALTER TABLE permission ADD CONSTRAINT permission_lock_kind_check CHECK (lock_kind IN ('dir', 'excl', 'top'));

INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('cash.supervise', 'cash', 'Kassa: nazoratchi (barcha kassalarda ishlash, kassirlar kassasini koʻrish)', 'money', 'special', 'cash');

INSERT INTO role_permission (role_id, permission_key)
SELECT rp.role_id, 'cash.supervise' FROM role_permission rp WHERE rp.permission_key = 'cash.approve'
ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT d.role_id, 'cash.supervise' FROM role_permission_default d WHERE d.permission_key = 'cash.approve'
ON CONFLICT DO NOTHING;

UPDATE permission SET lock_kind = 'top'
WHERE key IN ('cash.approve', 'payments.ytApprove', 'shortage.writeOff', 'hc.director', 'inventory.director');
UPDATE permission SET description = 'Kassa/bank chiqimini tasdiqlash (faqat Direktor va Bosh administrator)' WHERE key = 'cash.approve';
UPDATE permission SET description = 'Toʻlovlar: YT tasdigʻi (faqat Direktor va Bosh administrator)' WHERE key = 'payments.ytApprove';

-- Rol ruxsatlari oʻzgaradigan rollarning ochiq sessiyalari keyingi soʻrovda yangilanadi (XV-4).
UPDATE role SET perm_version = perm_version + 1
WHERE code NOT IN ('DIRECTOR', 'ADMIN')
  AND id IN (SELECT rp.role_id FROM role_permission rp JOIN permission p ON p.key = rp.permission_key WHERE p.lock_kind = 'top');

DELETE FROM role_permission rp USING role r, permission p
WHERE r.id = rp.role_id AND p.key = rp.permission_key AND p.lock_kind = 'top' AND r.code NOT IN ('DIRECTOR', 'ADMIN');
DELETE FROM role_permission_default rp USING role r, permission p
WHERE r.id = rp.role_id AND p.key = rp.permission_key AND p.lock_kind = 'top' AND r.code NOT IN ('DIRECTOR', 'ADMIN');

-- Bosh administrator — pul tasdiqlarining hammasida (Direktor bilan teng).
INSERT INTO role_permission (role_id, permission_key)
SELECT r.id, p.key FROM role r, permission p WHERE r.code = 'ADMIN' AND p.lock_kind = 'top'
ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT r.id, p.key FROM role r, permission p WHERE r.code = 'ADMIN' AND p.lock_kind = 'top'
ON CONFLICT DO NOTHING;
