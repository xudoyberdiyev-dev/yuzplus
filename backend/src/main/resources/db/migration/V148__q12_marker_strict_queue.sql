-- Q12-1 (egasi 12.12.2026, NQ markirovkachi): markirovkachida ham qatʼiy navbat — «Keyingisini olish» eng eski boshlanmagan
-- buyurtmani beradi (avval unga navbatsiz berilgani, keyin shoshilinch, keyin «Markirovkada»ga oʻtgan vaqti boʻyicha); tanlov roʻyxati
-- yoʻq. Ombor mudiri «Navbatsiz berish» (orders.outOfQueue) markirovkachiga ham — sabab majburiy, audit.
-- Egasi: «hozircha shu, lekin oʻzgarishi mumkin» → sozlama markerStrictQueue (1 — yoqilgan, standart; 0 — avvalgi roʻyxat koʻrinishi).

ALTER TABLE sales_order
    ADD COLUMN assigned_marker_id      BIGINT        REFERENCES employee (id),
    ADD COLUMN assigned_marker_by      BIGINT        REFERENCES employee (id),
    ADD COLUMN assigned_marker_at      TIMESTAMPTZ,
    ADD COLUMN assigned_marker_reason  VARCHAR(300);
COMMENT ON COLUMN sales_order.assigned_marker_id IS 'Q12-1: Ombor mudiri navbatsiz bergan markirovkachi (uning «Keyingisi»da birinchi)';

CREATE INDEX sales_order_mark_queue_idx ON sales_order (branch_id, status_changed_at, id) WHERE status = 'MARKING' AND marker_id IS NULL;

INSERT INTO app_setting (key, value) VALUES ('markerStrictQueue', 1) ON CONFLICT (key) DO NOTHING;
