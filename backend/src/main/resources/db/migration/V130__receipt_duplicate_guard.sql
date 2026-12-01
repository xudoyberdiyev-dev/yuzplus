-- KR1 (egasi 01.12.2026): takror kirimning oldini olish.
-- Indeks faqat hisob-faktura raqamiga: yuk xati raqami kutilgan kirimni (KK) qisman qabul qilishda takrorlanadi —
-- u ilova darajasida tekshiriladi (shu KK kirimlari bundan mustasno).
-- 1) Bir filialda bir taʼminotchidan bir xil hisob-faktura (yoki yuk xati) raqami bilan bekor qilinmagan ikkinchi kirim — taqiq.
--    Raqam normallashtiriladi: boʻsh joylarsiz, katta harf. Mavjud takrorlar boʻlsa indeks YARATILMAYDI (production maʼlumoti
--    oʻzgartirilmaydi) — ilova darajasidagi tekshiruv (tranzaksiya qulfi bilan) baribir ishlaydi; roʻyxat: GET /api/receipts/duplicate-invoices.
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM receipt
        WHERE status <> 'CANCELLED' AND factura_number IS NOT NULL AND btrim(factura_number) <> ''
        GROUP BY branch_id, supplier_id, upper(regexp_replace(factura_number, '\s', '', 'g'))
        HAVING count(*) > 1) THEN
        CREATE UNIQUE INDEX receipt_factura_number_uniq
            ON receipt (branch_id, supplier_id, upper(regexp_replace(factura_number, '\s', '', 'g')))
            WHERE status <> 'CANCELLED' AND factura_number IS NOT NULL AND btrim(factura_number) <> '';
    ELSE
        RAISE NOTICE 'KR1: mavjud takror hisob-faktura raqamlari bor — receipt_factura_number_uniq yaratilmadi';
    END IF;
END $$;

-- 2) Ogohlantirish oynasi: shu taʼminotchidan shu mahsulot+partiya shuncha kun ichida kiritilgan boʻlsa (sozlamada).
INSERT INTO app_setting (key, value) VALUES ('receiptDupDays', 30) ON CONFLICT (key) DO NOTHING;
