-- MK2 (egasi 23.12.2026 13:57): qatʼiy rejim — «Kirimda yoʻq kod markirovkadan oʻtmaydi» (markingStrictCodes).
-- 0 — oʻchiq (standart): MK1 ogohlantirish rejimi oʻzgarmaydi; 1 — reyestrda boʻlmagan yoki boshqa filial / holatdagi kod
-- markirovkada rad etiladi («kodsiz qoldiq» tugaguncha reyestrda yoʻq kod qabul qilinadi). Faqat «Yangi imkoniyatlar» kaliti bilan.
INSERT INTO app_setting (key, value) VALUES ('markingStrictCodes', 0) ON CONFLICT (key) DO NOTHING;
