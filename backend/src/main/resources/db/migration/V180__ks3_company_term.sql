-- KS3: kompaniya atamasi — «dori» (farmatsevtika), «tovar», «mahsulot». NULL — avtomatik: farmatsevtika moduli yoqiq boʻlsa «dori», aks holda «tovar».
-- Oʻrnatadi faqat super admin (kompaniya kartasi → «Modullar» → «Atama»).
ALTER TABLE company ADD COLUMN term text CHECK (term IN ('dori', 'tovar', 'mahsulot'));
