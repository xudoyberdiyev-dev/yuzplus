-- HQ3 (egasi 01.12.2026): kirimda yaroqlilik muddati shuncha kundan kam qolgan partiya — ogohlantirish (bloklamaydi). Sozlamada o'zgaradi.
INSERT INTO app_setting (key, value) VALUES ('receiptMinShelfDays', 90) ON CONFLICT (key) DO NOTHING;
