-- KS1 (V2): kompaniya modullari — company_feature jadvalida «mod_*» kalitlari (V157 da shu maqsad uchun rejalashtirilgan).
-- Orqaga mos: mavjud (farmatsevtika) kompaniyada hozir ishlayotgan hamma narsa YOQIQ qoladi — xodimlar uchun hech narsa oʻzgarmaydi.
-- Hali qurilmagan modullar (kasr miqdor, tara) — oʻchiq.
INSERT INTO company_feature (key, enabled) VALUES
    ('mod_batch_expiry', true),
    ('mod_marking', true),
    ('mod_driver_app', true),
    ('mod_pharma', true),
    ('mod_fractional_qty', false),
    ('mod_tara', false)
ON CONFLICT (key) DO NOTHING;
