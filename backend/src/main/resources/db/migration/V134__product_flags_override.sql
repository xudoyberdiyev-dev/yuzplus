-- V1T-3 (egasi 03.12.2026): «Markirovka majburiy» va «Nazoratdagi» belgilari harakatdan keyin ham oʻzgartirilishi mumkin —
-- alohida ruxsat bilan (standart faqat Direktor). Birlik va qadoq soni qulfda qoladi; sabab majburiy, audit.
INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('products.flagsOverride', 'products', 'Mahsulot: markirovka/nazorat belgisini harakatdan keyin oʻzgartirish', 'ref', 'special', 'products');
INSERT INTO role_permission (role_id, permission_key)
SELECT r.id, 'products.flagsOverride' FROM role r WHERE r.code = 'DIRECTOR';
INSERT INTO role_permission_default (role_id, permission_key)
SELECT r.id, 'products.flagsOverride' FROM role r WHERE r.system AND r.code = 'DIRECTOR';
