-- V2-M4-2 (egasi 21.12.2026 00:10, NAVBAT 2): javobgarlik jurnali — «har soʻm har lahzada kimningdir qoʻlida».
-- Ikki tomonlama yozuv: har harakat «kimdan» → «kimga» musbat summa. Qoldiq (kim qoʻlida qancha) = kirgan − chiqqan, faqat jurnaldan.
-- Egalari: CUSTOMER (counterparty), DRIVER (employee), CASHBOX (money_account — kassa/bank), ONLINE (trip_online_payment — tasdiq kutadi),
-- LOSS (filial — hisobdan chiqarilgan kamomad), OPENING (filial — jurnal boshlangʻich qoldigʻi).
-- Buxgalteriya qarzi (PartyLedger) bu yerda oʻzgarmaydi — bu javobgarlik va dalil qatlami. Faqat qoʻshiladi: UPDATE/DELETE taqiqlangan.
CREATE TABLE custody_entry (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    branch_id   BIGINT         NOT NULL REFERENCES branch (id),
    event       VARCHAR(24)    NOT NULL CHECK (event IN ('CASH_COLLECTED', 'ONLINE_PENDING', 'ONLINE_CONFIRMED', 'ONLINE_REJECTED',
                                                         'CASH_HANDOVER', 'CASH_UNPAID', 'CASH_OVERAGE', 'DRIVER_SHORTAGE',
                                                         'SHORTAGE_REPAID', 'SHORTAGE_WRITTEN_OFF', 'DEBT_CLAIMED_PAID', 'OPENING')),
    from_type   VARCHAR(10)    NOT NULL CHECK (from_type IN ('CUSTOMER', 'DRIVER', 'CASHBOX', 'ONLINE', 'LOSS', 'OPENING')),
    from_id     BIGINT         NOT NULL,
    to_type     VARCHAR(10)    NOT NULL CHECK (to_type IN ('CUSTOMER', 'DRIVER', 'CASHBOX', 'ONLINE', 'LOSS', 'OPENING')),
    to_id       BIGINT         NOT NULL,
    amount      NUMERIC(18, 2) NOT NULL CHECK (amount > 0),
    trip_id     BIGINT         REFERENCES trip (id),
    stop_id     BIGINT         REFERENCES trip_stop (id),
    order_id    BIGINT         REFERENCES sales_order (id),
    note        VARCHAR(300),
    created_by  BIGINT         REFERENCES employee (id),
    created_at  TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CHECK (from_type <> to_type OR from_id <> to_id)
);
CREATE INDEX custody_entry_to_idx ON custody_entry (to_type, to_id, branch_id);
CREATE INDEX custody_entry_from_idx ON custody_entry (from_type, from_id, branch_id);
CREATE INDEX custody_entry_branch_idx ON custody_entry (branch_id, id DESC);
CREATE INDEX custody_entry_trip_idx ON custody_entry (trip_id) WHERE trip_id IS NOT NULL;

CREATE FUNCTION yuzplus_custody_entry_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'custody_entry: jurnal faqat qoʻshiladi' USING ERRCODE = 'check_violation';
END;
$$;
CREATE TRIGGER custody_entry_guard BEFORE UPDATE OR DELETE ON custody_entry
    FOR EACH ROW EXECUTE FUNCTION yuzplus_custody_entry_guard();
CREATE TRIGGER custody_entry_no_truncate BEFORE TRUNCATE ON custody_entry
    FOR EACH STATEMENT EXECUTE FUNCTION yuzplus_custody_entry_guard();

-- Boshlangʻich qoldiq (jurnal yoqilgan paytdagi holat), toki qoldiqlar birinchi kundan toʻgʻri boʻlsin:
-- 1) haydovchidagi naqd — bekatda olingan, kassaga hali topshirilmagan;
INSERT INTO custody_entry (branch_id, event, from_type, from_id, to_type, to_id, amount, trip_id, stop_id, order_id, note, created_at)
SELECT t.branch_id, 'OPENING', 'OPENING', t.branch_id, 'DRIVER', t.driver_id, s.cash_collected, t.id, s.id, s.order_id,
       'Jurnal boshlanishi: haydovchidagi naqd', now()
FROM trip_stop s JOIN trip t ON t.id = s.trip_id
WHERE s.active AND s.cash_collected > 0 AND s.cash_payment_id IS NULL AND s.cash_accept_id IS NULL
  AND t.status IN ('IN_TRANSIT', 'RETURN_WAIT');
-- 2) tasdiq kutayotgan online toʻlovlar;
INSERT INTO custody_entry (branch_id, event, from_type, from_id, to_type, to_id, amount, trip_id, stop_id, note, created_at)
SELECT p.branch_id, 'OPENING', 'OPENING', p.branch_id, 'ONLINE', p.id, p.amount, p.trip_id, p.stop_id,
       'Jurnal boshlanishi: tasdiq kutayotgan online toʻlov', now()
FROM trip_online_payment p WHERE p.status = 'PENDING';
-- 3) yopilmagan haydovchi kamomadi;
INSERT INTO custody_entry (branch_id, event, from_type, from_id, to_type, to_id, amount, note, created_at)
SELECT b.branch_id, 'OPENING', 'OPENING', b.branch_id, 'DRIVER', b.employee_id, b.balance, 'Jurnal boshlanishi: yopilmagan kamomad', now()
FROM employee_shortage_balance b WHERE b.balance > 0;
-- 4) «mijoz haydovchiga toʻladim dedi» deb belgilangan qarzlar (V2-M4-1).
INSERT INTO custody_entry (branch_id, event, from_type, from_id, to_type, to_id, amount, trip_id, stop_id, order_id, note, created_at)
SELECT dc.branch_id, 'OPENING', 'OPENING', dc.branch_id, 'DRIVER', dc.driver_id, dc.amount, dc.trip_id, dc.stop_id, dc.order_id,
       'Jurnal boshlanishi: mijoz «haydovchiga toʻladim» dedi', now()
FROM debt_confirmation dc WHERE dc.status = 'CUSTOMER_CLAIMS_PAID';
