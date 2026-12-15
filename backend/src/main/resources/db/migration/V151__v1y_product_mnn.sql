-- V1Y-1 (PLAN.md): mahsulotning ixtiyoriy «Xalqaro nomi (MNN)» maydoni.
-- Qidiruv uchun alohida indeks kerak emas: MNN ilova tomonida `search_text` ga qo'shiladi (mavjud product_search_trgm GIN indeksi).
ALTER TABLE product ADD COLUMN mnn VARCHAR(300) CHECK (mnn IS NULL OR btrim(mnn) <> '');

COMMENT ON COLUMN product.mnn IS 'Xalqaro nomi (MNN/INN), ixtiyoriy; qidiruvda search_text orqali topiladi';
