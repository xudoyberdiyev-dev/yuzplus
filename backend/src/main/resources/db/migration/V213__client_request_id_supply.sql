-- Takroriy yuborishdan himoya (V209 davomi): reysga avans, YB ga qaytarish (QY), kirim (KR), kutilayotgan kirim (KK). Yoʻl xarajatida
-- kalit avvaldan bor (trip_expense.client_uuid, V114). Orqaga mos: ustun NULL boʻlishi mumkin (eski kod va eski qatorlar — kalitsiz),
-- indeks faqat NULL boʻlmaganlarga. Oʻzgartirishni taqiqlovchi triggerlar faqat UPDATE/DELETE da — INSERT ga tegmaydi.
ALTER TABLE trip_advance ADD COLUMN client_request_id UUID;
ALTER TABLE supplier_return ADD COLUMN client_request_id UUID;
ALTER TABLE receipt ADD COLUMN client_request_id UUID;
ALTER TABLE expected_receipt ADD COLUMN client_request_id UUID;

CREATE UNIQUE INDEX trip_advance_client_request_uq ON trip_advance (client_request_id) WHERE client_request_id IS NOT NULL;
CREATE UNIQUE INDEX supplier_return_client_request_uq ON supplier_return (client_request_id) WHERE client_request_id IS NOT NULL;
CREATE UNIQUE INDEX receipt_client_request_uq ON receipt (client_request_id) WHERE client_request_id IS NOT NULL;
CREATE UNIQUE INDEX expected_receipt_client_request_uq ON expected_receipt (client_request_id) WHERE client_request_id IS NOT NULL;
