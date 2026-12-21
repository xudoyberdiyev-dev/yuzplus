-- TK-4/3: rekolkatsiya boʻyicha mijozlardan qaytarish. RQ dan har yetkazilgan sotuv uchun QM loyihasi («Qabul kutilmoqda»)
-- yaratiladi — qator sababi RECALL (faqat rekolkatsiya orqali), hujjat rekolkatsiyaga bogʻlanadi (recall_id). Qabul — oddiy QM
-- qabuli (tovar Karantinga, mijoz qarzi kamayadi). Mavjud yozuvlar oʻzgarmaydi.
ALTER TABLE customer_return_line DROP CONSTRAINT customer_return_line_reason_check;
ALTER TABLE customer_return_line ADD CONSTRAINT customer_return_line_reason_check
    CHECK (reason IN ('EXPIRING', 'DAMAGED', 'WRONG_ITEM', 'REFUSED', 'OTHER', 'RECALL'));

ALTER TABLE customer_return ADD COLUMN recall_id BIGINT REFERENCES batch_recall (id);
CREATE INDEX customer_return_recall_idx ON customer_return (recall_id) WHERE recall_id IS NOT NULL;
