-- Takroriy yuborishdan himoya — ombor hujjatlari (V209 davomi): HC, ZK, OK, FS. Javob yoʻqolib xodim qayta bosganda (yoki qoralama
-- avtomatik qayta saqlanganda) ikkinchi hujjat yaratilmaydi. Inventarizatsiya kerak emas: omborda bitta faol hujjat (V39 UNIQUE).
-- Orqaga mos: ustun NULL boʻlishi mumkin, indeks faqat NULL boʻlmaganlarga.
ALTER TABLE write_off ADD COLUMN client_request_id UUID;
ALTER TABLE zone_transfer ADD COLUMN client_request_id UUID;
ALTER TABLE warehouse_transfer ADD COLUMN client_request_id UUID;
ALTER TABLE branch_sale ADD COLUMN client_request_id UUID;

CREATE UNIQUE INDEX write_off_client_request_uq ON write_off (client_request_id) WHERE client_request_id IS NOT NULL;
CREATE UNIQUE INDEX zone_transfer_client_request_uq ON zone_transfer (client_request_id) WHERE client_request_id IS NOT NULL;
CREATE UNIQUE INDEX warehouse_transfer_client_request_uq ON warehouse_transfer (client_request_id) WHERE client_request_id IS NOT NULL;
CREATE UNIQUE INDEX branch_sale_client_request_uq ON branch_sale (client_request_id) WHERE client_request_id IS NOT NULL;
