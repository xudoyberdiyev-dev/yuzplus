-- Mahalliy reliz mashqi uchun qoʻshimcha SOXTA maʼlumot (scripts/s1/gen.sql dan keyin; faqat mahalliy sinov bazasi, V157 sxema).
-- gen.sql da yoʻq narsalar: kassa/bank hisoblari va harakati, koʻchirma, kun yopish, bonus, filiallar qarzi, Telegram, mobil token,
-- reys (haydovchidagi naqd, kutilayotgan online toʻlov, kamomad, qaytgan tovar) — V174/V175 boshlangʻich yozuvlari sinalsin.
\set ON_ERROR_STOP 1
-- hisoblar
INSERT INTO money_account (id, branch_id, kind, code, name, account_no) OVERRIDING SYSTEM VALUE
SELECT b*10+k, b, (ARRAY['CASH','TERMINAL','BANK'])[k], 'M'||b||k, 'Hisob '||b||k, CASE WHEN k=3 THEN '2020'||b END FROM generate_series(1,4) b, generate_series(1,3) k;
INSERT INTO money_move (account_id, move_date, amount, doc_type, doc_id, doc_number, employee_id)
SELECT b*10+k, current_date-n%30, 1000000.55+n*1000, 'KO', b*100000+k*10000+n, 'KO-'||b||k||n, 4 FROM generate_series(1,4) b, generate_series(1,3) k, generate_series(1,200) n;
INSERT INTO money_move (account_id, move_date, amount, doc_type, doc_id, doc_number, employee_id)
SELECT b*10+k, current_date-n%30, -(500000.25+n*100), 'KO', b*100000+k*10000+n, 'KC-'||b||k||n, 4 FROM generate_series(1,4) b, generate_series(1,3) k, generate_series(1,200) n;
INSERT INTO money_transfer (number, branch_id, from_account_id, to_account_id, transfer_date, amount, status, created_by, cancel_reason)
SELECT 'IO-'||b||n, b, b*10+1, b*10+3, current_date-n, 100000+n, CASE WHEN n%5=0 THEN 'CANCELLED' ELSE 'POSTED' END, 4, CASE WHEN n%5=0 THEN 'xato' END FROM generate_series(1,4) b, generate_series(1,20) n;
INSERT INTO cash_day_close (account_id, close_date, expected, counted, diff, denominations, closed_by, status)
SELECT b*10+1, current_date-n, 1000000, 1000000, 0, '{}', 4, 'PENDING' FROM generate_series(1,4) b, generate_series(5,5) n;
INSERT INTO branch_ledger (debtor_branch_id, creditor_branch_id, amount, doc_type, doc_id, doc_number, created_by) SELECT 1,2,1000.10+n,'FS',n,'FS-'||n,1 FROM generate_series(1,20) n;
INSERT INTO supplier_bonus_ledger (branch_id, supplier_id, amount, doc_type, doc_id, doc_number, employee_id) SELECT n%4+1,5001+n,777.77+n,'BN',n,'BN-'||n,1 FROM generate_series(1,20) n;
INSERT INTO mobile_device_token (employee_id, token_hash, revoked_at, revoke_reason) SELECT e, md5(e::text)||md5(e::text), CASE WHEN e%3=0 THEN now() END, CASE WHEN e%3=0 THEN 'LOGOUT' END FROM generate_series(100,130) e;
INSERT INTO employee_telegram (employee_id, chat_id) SELECT e, 9000+e FROM generate_series(1,20) e;
UPDATE employee SET role_id=(SELECT id FROM role WHERE code='DRIVER') WHERE id>=100;
UPDATE employee SET role_id=(SELECT id FROM role WHERE code='CASHIER') WHERE id BETWEEN 4 AND 10;
UPDATE employee SET status='BLOCKED' WHERE id=99;
-- reyslar (haydovchidagi naqd, kutayotgan online toʻlov, kamomad, qaytgan tovar)
SET session_replication_role=replica;
INSERT INTO vehicle (id, branch_id, plate_number, model) OVERRIDING SYSTEM VALUE VALUES (1, 1, '01A001AA', 'Damas');
INSERT INTO trip (id, number, branch_id, vehicle_id, driver_id, trip_date, status, places, created_by) OVERRIDING SYSTEM VALUE
SELECT n, 'RS-'||n, n%4+1, 1, 100+n, current_date, CASE WHEN n%2=0 THEN 'IN_TRANSIT' ELSE 'RETURN_WAIT' END, 5, 1 FROM generate_series(1,12) n;
INSERT INTO trip_stop (id, trip_id, order_id, seq, places, active, outcome, outcome_at, cash_collected) OVERRIDING SYSTEM VALUE
SELECT row_number() over (), (o.id%12)+1, o.id, row_number() over (), 1, true, 'DELIVERED', now(), 12345.67+o.id FROM sales_order o WHERE status='DELIVERED' ORDER BY o.id DESC LIMIT 60;
INSERT INTO trip_online_payment (stop_id, trip_id, branch_id, customer_id, amount, method, status, created_by)
SELECT s.id, s.trip_id, t.branch_id, 1, 5000.5+s.id, 'CLICK','PENDING',1 FROM trip_stop s JOIN trip t ON t.id=s.trip_id WHERE s.id%6=0;
INSERT INTO employee_shortage (branch_id, employee_id, kind, amount, trip_id, trip_cash_accept_id, created_by) SELECT n%4+1,100+n,'SHORTAGE',333.33+n,n,n,1 FROM generate_series(1,5) n;
INSERT INTO employee_shortage_balance (branch_id, employee_id, balance) SELECT branch_id, employee_id, amount FROM employee_shortage;
SET session_replication_role=origin;
CREATE TEMP TABLE pl AS SELECT * FROM party_ledger;
SET session_replication_role=replica; DELETE FROM party_ledger; SET session_replication_role=origin;
INSERT INTO party_ledger OVERRIDING SYSTEM VALUE SELECT * FROM pl ORDER BY id;
UPDATE money_account a SET balance = (SELECT sum(amount) FROM money_move m WHERE m.account_id=a.id);
SET session_replication_role=replica;
INSERT INTO sales_return_pending (order_id, sale_id, batch_id, product_id, warehouse_id, qty)
SELECT s.order_id, l.sale_id, l.batch_id, l.product_id, sa.warehouse_id, l.qty FROM trip_stop s JOIN sale sa ON sa.order_id=s.order_id JOIN LATERAL (SELECT * FROM sale_line x WHERE x.sale_id=sa.id ORDER BY id LIMIT 1) l ON true WHERE s.id%5=0;
SET session_replication_role=origin;
-- V207 (partiya kaliti): bitta mahsulotda bir xil koʻrinadigan raqamlar (lotin/kirill, boʻsh joy, uzilmaydigan boʻsh joy, kichik harf, uzun
-- tire, bonus «-B») va bitta omborda ikki marta oʻtkazilgan BQ — 27.12 bunga yoʻl qoʻyadi, migratsiya yiqilmasligi kerak.
INSERT INTO batch (id, product_id, number, expiry_date, cost, bonus, source_type) OVERRIDING SYSTEM VALUE VALUES
 (900001,1,'AB-123','2029-01-01',100,false,'BQ'), (900002,1,U&'\0410\0412-123','2029-01-01',100,false,'BQ'), (900003,1,' ab-123 ','2029-01-01',100,false,'BQ'),
 (900004,1,U&'AB\2013123','2029-01-01',100,false,'BQ'), (900005,1,U&'AB\00A0-123','2029-01-01',100,false,'BQ'), (900006,1,'AB-123-B','2029-01-01',0,true,'BQ'),
 (900007,1,U&'\200B','2029-01-01',100,false,'BQ');
SET session_replication_role=replica;
INSERT INTO opening_balance (id, number, branch_id, warehouse_id, cutoff_date, status, created_by, posted_by, posted_at) OVERRIDING SYSTEM VALUE VALUES
 (900001,'BQ-1',1,1,current_date-3,'POSTED',1,1,now()), (900002,'BQ-2',1,1,current_date-3,'POSTED',1,1,now()),
 (900003,'BQ-3',1,1,current_date-3,'DRAFT',1,NULL,NULL), (900004,'BQ-4',1,1,current_date-3,'DRAFT',1,NULL,NULL), (900005,'BQ-5',1,2,current_date-3,'DRAFT',1,NULL,NULL);
INSERT INTO opening_balance_line (opening_id, line_no, product_id, zone_id, batch_number, expiry_date, cost, qty, batch_id) VALUES
 (900001,1,1,1,'AB-123','2029-01-01',100,5,900001), (900002,1,1,1,U&'\0410\0412-123','2029-01-01',100,5,900002),
 (900003,1,1,1,'ab-123','2029-01-01',100,5,NULL), (900004,1,1,1,'YANGI-1','2029-01-01',100,5,NULL), (900005,1,1,4,'ab-123','2029-01-01',100,5,NULL);
SET session_replication_role=origin;
-- gen.sql id’larni qoʻlda beradi — ketma-ketliklar siljitiladi (rollback’dan keyingi yozish tekshiruvi uchun)
SELECT setval(pg_get_serial_sequence('employee','id'), 100000), setval(pg_get_serial_sequence('stock_move','id'), 9000000000),
       setval(pg_get_serial_sequence('customer_return','id'), 1000), setval(pg_get_serial_sequence('batch','id'), 1000000);
