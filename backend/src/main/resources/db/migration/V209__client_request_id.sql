-- Takroriy yuborishdan himoya (20-ssenariy): soʻrov serverda bajarilib, javob brauzerga yetmasa, xodim qayta bosadi. Forma ochilganda
-- frontend bitta kalit (UUID) yaratadi va yaratish soʻroviga qoʻshadi; shu kalit bilan hujjat bor boʻlsa — yangisi yaratilmaydi,
-- mavjudi qaytariladi (uz.yuzplus.shared.db.ClientRequests). Kompaniyalar alohida sxemada — noyoblik sxema ichida (= kompaniya ichida).
-- Orqaga mos: ustun NULL boʻlishi mumkin (eski kod va eski qatorlar — kalitsiz), indeks faqat NULL boʻlmaganlarga.
ALTER TABLE customer_payment ADD COLUMN client_request_id UUID;
ALTER TABLE supplier_payment ADD COLUMN client_request_id UUID;
ALTER TABLE cash_op ADD COLUMN client_request_id UUID;
ALTER TABLE money_transfer ADD COLUMN client_request_id UUID;
ALTER TABLE customer_return ADD COLUMN client_request_id UUID;

CREATE UNIQUE INDEX customer_payment_client_request_uq ON customer_payment (client_request_id) WHERE client_request_id IS NOT NULL;
CREATE UNIQUE INDEX supplier_payment_client_request_uq ON supplier_payment (client_request_id) WHERE client_request_id IS NOT NULL;
CREATE UNIQUE INDEX cash_op_client_request_uq ON cash_op (client_request_id) WHERE client_request_id IS NOT NULL;
CREATE UNIQUE INDEX money_transfer_client_request_uq ON money_transfer (client_request_id) WHERE client_request_id IS NOT NULL;
CREATE UNIQUE INDEX customer_return_client_request_uq ON customer_return (client_request_id) WHERE client_request_id IS NOT NULL;
