-- TOP-TOZA START (egasi qarori 28.12.2026): yangi boʻsh bazada 1-kompaniya (public) — faqat texnik joy.
-- Ilova ishga tushishida (CompanyOneSync) 1-kompaniya platformada ROʻYXATGA OLINAYOTGANDA belgilanadi: qatʼiy rejim + boʻsh public
-- (xodim va tashkilot yoʻq). Mavjud bazalarda 1-kompaniya qatori allaqachon bor — belgi false qoladi (xatti-harakat oʻzgarmaydi).
-- Texnik kompaniya super admin roʻyxatlari, kartalari, hisob-kitob va statistikasida koʻrinmaydi; unda xodim va kirish yoʻli yoʻq.
ALTER TABLE platform.company ADD COLUMN technical BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE platform.company ADD CONSTRAINT company_technical_only_one CHECK (NOT technical OR id = 1);
COMMENT ON COLUMN platform.company.technical IS 'Texnik 1-kompaniya (boʻsh public, toza oʻrnatish): platforma roʻyxat/statistikasida yoʻq';
