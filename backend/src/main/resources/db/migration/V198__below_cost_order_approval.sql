-- TK-9 (egasi 23.12.2026 13:57): tannarxdan past sotuv → Direktor yoki Bosh admin tasdigʻi («Yangi imkoniyatlar» kaliti ortida).
-- Orqaga mos: hamma ustun ixtiyoriy / standart qiymatli — eski kod ularni bilmasa ham ishlaydi.

-- 1) Buyurtma: operator tanlagan sabab (muddati yaqin / aksiya / doimiy mijoz / boshqa — izoh bilan) va tannarxdan pastdan
--    tashqari tasdiq darajasi (Bosh admin faqat shu daraja oʻzi yetsa tasdiqlaydi; boshqa Direktor sababi boʻlsa — faqat Direktor).
ALTER TABLE sales_order
    ADD COLUMN below_cost_reason VARCHAR(16) CHECK (below_cost_reason IN ('NEAR_EXPIRY', 'PROMO', 'REGULAR', 'OTHER')),
    ADD COLUMN below_cost_note VARCHAR(300),
    ADD COLUMN approval_level_other VARCHAR(16) CHECK (approval_level_other IN ('BRANCH', 'DIRECTOR')),
    ADD CONSTRAINT sales_order_below_cost_note_ck
        CHECK (below_cost_reason IS DISTINCT FROM 'OTHER' OR btrim(coalesce(below_cost_note, '')) <> '');
COMMENT ON COLUMN sales_order.below_cost_reason IS 'TK-9: sotuv narxi partiya tannarxidan past — operator sababi; NULL — tannarxdan past qator yoʻq';
COMMENT ON COLUMN sales_order.approval_level_other IS 'TK-9: tannarxdan past sababidan tashqari kerakli tasdiq darajasi (NULL — boshqa sabab yoʻq)';

-- 2) Narx yozuvi: tannarxdan past narxni Direktor oldindan tasdiqlagan (NO tasdigʻi) — qator darajasida, tasdiq paytidagi tannarx
--    chegarasi bilan. Buyurtmada partiya tannarxi shu chegaradan oshmasa qayta soʻralmaydi; NULL — oldindan tasdiq yoʻq.
ALTER TABLE price ADD COLUMN below_cost_approved_cost NUMERIC(18, 2) CHECK (below_cost_approved_cost >= 0);
ALTER TABLE batch_price ADD COLUMN below_cost_approved_cost NUMERIC(18, 2) CHECK (below_cost_approved_cost >= 0);
COMMENT ON COLUMN price.below_cost_approved_cost IS 'TK-9: tasdiq paytida narx tannarxdan past edi — Direktor tasdiqlagan tannarx chegarasi';
COMMENT ON COLUMN batch_price.below_cost_approved_cost IS 'TK-9: tasdiq paytida narx partiya tannarxidan past edi — Direktor tasdiqlagan chegara';

-- 3) Ruxsat: tannarxdan past sotuvli buyurtmani tasdiqlash — faqat Direktor va Bosh administrator («top» qulf).
INSERT INTO permission (key, module, description, grp, kind, page, lock_kind) VALUES
    ('approvals.belowCost', 'sales', 'Tasdiqlar: tannarxdan past sotuv (faqat Direktor va Bosh administrator)', 'sales', 'approve',
     'approvals', 'top');

INSERT INTO role_permission (role_id, permission_key)
SELECT r.id, 'approvals.belowCost' FROM role r WHERE r.code IN ('DIRECTOR', 'ADMIN')
ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT r.id, 'approvals.belowCost' FROM role r WHERE r.code IN ('DIRECTOR', 'ADMIN')
ON CONFLICT DO NOTHING;

UPDATE role SET perm_version = perm_version + 1
WHERE id IN (SELECT role_id FROM role_permission WHERE permission_key = 'approvals.belowCost');

-- 4) Tannarxni koʻrmaydigan xodim: standartdan farqli chegirma qiymatlari — xodim, mahsulot va kun boʻyicha (kunlik cheklov uchun).
CREATE TABLE below_cost_probe (
    employee_id   BIGINT        NOT NULL REFERENCES employee (id),
    product_id    BIGINT        NOT NULL REFERENCES product (id),
    day           DATE          NOT NULL,
    discount_pct  NUMERIC(5, 2) NOT NULL CHECK (discount_pct >= 0 AND discount_pct <= 100),
    branch_id     BIGINT        NOT NULL REFERENCES branch (id),
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    PRIMARY KEY (employee_id, product_id, day, discount_pct)
);
COMMENT ON TABLE below_cost_probe IS 'TK-9: xodim bir kunda mahsulotga bergan turli chegirma qiymatlari (prices.cost ruxsatisiz) — cheklov uchun';
