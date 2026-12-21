-- V2-M4-3 (egasi 21.12.2026 00:10, NAVBAT 2): qaytarish zanjiri — qaytgan tovar omborchi jismonan qabul qilguncha haydovchi javobgarligida.
-- «Yetkazilmadi» / «Qisman» → kutilayotgan vozvrat (sales_return_pending) bilan bir tranzaksiyada: OMBOR/MIJOZ → HAYDOVCHI (miqdor + sotuv narxida qiymat).
-- Omborchi sanab qabul qilganda: HAYDOVCHI → OMBOR (kelgan miqdor). Kam kelgani haydovchida qoladi (javobgarlik paneli koʻrsatadi; pulga
-- aylantirish qoidasi — egasi qarori bilan, bu yerda yoʻq). Faqat qoʻshiladi: UPDATE/DELETE/TRUNCATE taqiqlangan.
CREATE TABLE custody_goods_entry (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    branch_id   BIGINT         NOT NULL REFERENCES branch (id),
    event       VARCHAR(20)    NOT NULL CHECK (event IN ('RETURN_TO_CARRY', 'RETURN_RECEIVED', 'OPENING')),
    from_type   VARCHAR(10)    NOT NULL CHECK (from_type IN ('CUSTOMER', 'WAREHOUSE', 'DRIVER', 'OPENING')),
    from_id     BIGINT         NOT NULL,
    to_type     VARCHAR(10)    NOT NULL CHECK (to_type IN ('CUSTOMER', 'WAREHOUSE', 'DRIVER')),
    to_id       BIGINT         NOT NULL,
    pending_id  BIGINT         NOT NULL REFERENCES sales_return_pending (id),
    product_id  BIGINT         NOT NULL REFERENCES product (id),
    batch_id    BIGINT         NOT NULL REFERENCES batch (id),
    qty         INTEGER        NOT NULL CHECK (qty > 0),
    value       NUMERIC(18, 2) NOT NULL CHECK (value >= 0),
    trip_id     BIGINT         REFERENCES trip (id),
    order_id    BIGINT         NOT NULL REFERENCES sales_order (id),
    created_by  BIGINT         REFERENCES employee (id),
    created_at  TIMESTAMPTZ    NOT NULL DEFAULT now()
);
-- Bitta vozvrat qatori bir marta haydovchiga, bir marta omborga
CREATE UNIQUE INDEX custody_goods_entry_once ON custody_goods_entry (pending_id, event);
CREATE INDEX custody_goods_entry_driver_idx ON custody_goods_entry (to_type, to_id, branch_id);
CREATE INDEX custody_goods_entry_from_idx ON custody_goods_entry (from_type, from_id, branch_id);

CREATE TRIGGER custody_goods_entry_guard BEFORE UPDATE OR DELETE ON custody_goods_entry
    FOR EACH ROW EXECUTE FUNCTION yuzplus_custody_entry_guard();
CREATE TRIGGER custody_goods_entry_no_truncate BEFORE TRUNCATE ON custody_goods_entry
    FOR EACH STATEMENT EXECUTE FUNCTION yuzplus_custody_entry_guard();

-- Boshlangʻich holat: hali qabul qilinmagan vozvratlar — oxirgi reys haydovchisida (OPENING; keyingi qabul RETURN_RECEIVED bilan yopadi)
INSERT INTO custody_goods_entry (branch_id, event, from_type, from_id, to_type, to_id, pending_id, product_id, batch_id, qty, value, trip_id, order_id)
SELECT o.branch_id, 'OPENING', 'OPENING', o.branch_id, 'DRIVER', st.driver_id, r.id, r.product_id, r.batch_id, r.qty,
       round(coalesce((SELECT max(l.price) FROM sales_return_line l WHERE l.return_id = r.return_id AND l.batch_id = r.batch_id),
                      (SELECT max(l.price) FROM sale_line l WHERE l.sale_id = r.sale_id AND l.batch_id = r.batch_id), 0) * r.qty, 2),
       st.trip_id, r.order_id
FROM sales_return_pending r JOIN sales_order o ON o.id = r.order_id
JOIN LATERAL (SELECT t.driver_id, t.id AS trip_id FROM trip_stop s JOIN trip t ON t.id = s.trip_id
              WHERE s.order_id = r.order_id AND s.active ORDER BY s.id DESC LIMIT 1) st ON true
WHERE r.received_at IS NULL;
