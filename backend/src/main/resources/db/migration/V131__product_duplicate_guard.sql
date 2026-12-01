-- DP1 (egasi 01.12.2026): dublikat mahsulot qoʻshilmasin.
-- 1) Nomni normallashtirish (yagona manba — shu funksiya; ilova ham shuni chaqiradi):
--    kichik harf; №/No/N + raqam → n<raqam>; мг→mg, мл→ml, таб→tab; kirill-lotin oʻxshash harflar → lotin;
--    boʻsh joy va tinish belgilari olib tashlanadi («500 mg» = «500mg» = «500-MG»).
CREATE FUNCTION product_norm_name(t text) RETURNS text
    LANGUAGE sql IMMUTABLE PARALLEL SAFE STRICT AS $$
SELECT regexp_replace(
           translate(
               replace(replace(replace(
                   regexp_replace(lower(t), '(№|\mno\.?|\mn\.?)\s*([0-9])', 'n\2', 'g'),
                   'мг', 'mg'), 'мл', 'ml'), 'таб', 'tab'),
               'авекмнорстухіјё', 'abekmhopctyxije'),
           '[^[:alnum:]]+', '', 'g')
$$;

-- Hosila ustun (biznes maʼlumoti oʻzgarmaydi): indeks va qidiruv uchun.
ALTER TABLE product ADD COLUMN norm_name TEXT GENERATED ALWAYS AS (product_norm_name(name)) STORED;
CREATE INDEX product_norm_name_trgm ON product USING gin (norm_name gin_trgm_ops);

-- 2) Qattiq taqiq: ishlab chiqaruvchi + normallashtirilgan nom yagona. Mavjud dublikatlar boʻlsa indeks YARATILMAYDI
--    (production maʼlumoti oʻzgartirilmaydi) — ilova tekshiruvi (qulf bilan) baribir ishlaydi; roʻyxat: «Ehtimoliy dublikatlar».
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM product GROUP BY coalesce(manufacturer_id, 0), norm_name HAVING count(*) > 1) THEN
        CREATE UNIQUE INDEX product_maker_norm_name_uniq ON product (coalesce(manufacturer_id, 0), norm_name);
    ELSE
        RAISE NOTICE 'DP1: mavjud dublikat mahsulotlar bor — product_maker_norm_name_uniq yaratilmadi';
    END IF;
END $$;

-- 3) «Shtrix-kodi yoʻq» istisnosi — alohida ruxsat (standart Direktor, Admin).
INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('products.noBarcode', 'products', 'Mahsulotlar: shtrix-kodsiz qoʻshish (sabab bilan)', 'ref', 'special', 'products');
INSERT INTO role_permission (role_id, permission_key)
SELECT r.id, 'products.noBarcode' FROM role r WHERE r.code IN ('DIRECTOR', 'ADMIN');
INSERT INTO role_permission_default (role_id, permission_key)
SELECT r.id, 'products.noBarcode' FROM role r WHERE r.system AND r.code IN ('DIRECTOR', 'ADMIN');
