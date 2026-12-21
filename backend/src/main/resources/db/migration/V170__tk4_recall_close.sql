-- TK-4/4: rekolkatsiyani yopish. Shart: kutilayotgan QM yoʻq va seriya partiyalaridan omborlarda qoldiq qolmagan (taʼminotchiga
-- QY bilan qaytarilgan yoki hisobdan chiqarilgan). Yopilganda seriya bloki olinadi (batch_recall_batch.active = false) — keyin shu
-- seriya qayta kirim qilinsa sotiladi (kerak boʻlsa yangi rekolkatsiya ochiladi). Yopish izohi saqlanadi.
ALTER TABLE batch_recall ADD COLUMN close_note VARCHAR(500);
