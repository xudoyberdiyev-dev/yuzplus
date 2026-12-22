-- SA2-2: tarif limiti kompaniya «xonasida» — omborlar limitidan oshib boʻlmaydi (Qoidalar «Tariflar va limitlar»).
-- Platforma yozadi (yaratishda va tarif oʻzgarganda); NULL — cheklovsiz (1-kompaniya tarif oʻzgarguncha).
ALTER TABLE company ADD COLUMN max_warehouses INTEGER CHECK (max_warehouses > 0);
COMMENT ON COLUMN company.max_warehouses IS 'SA2: tarif boʻyicha faol omborlar limiti; NULL — cheklovsiz';
