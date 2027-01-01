-- Takroriy yuborishdan himoya (V209 davomi): avansni hisobga olish (AH), filiallararo toʻlov (FIO) va xodim kamomadini yopish
-- (qaytardi / hisobdan chiqarish). Qisman summada takror soʻrov ikkinchi yozuv yaratardi. Orqaga mos: ustunlar NULL boʻlishi mumkin
-- (eski kod va eski qatorlar — kalitsiz), indekslar faqat NULL boʻlmaganlarga.
ALTER TABLE advance_offset ADD COLUMN client_request_id UUID;
-- AH summasi soʻrovdan farq qilishi mumkin (soʻralgan — «koʻpi bilan»): takror soʻrov soʻralgan shart (summa va taqsimot) bilan solishtiriladi
ALTER TABLE advance_offset ADD COLUMN client_request_terms TEXT;
ALTER TABLE branch_payment ADD COLUMN client_request_id UUID;
ALTER TABLE employee_shortage ADD COLUMN client_request_id UUID;

CREATE UNIQUE INDEX advance_offset_client_request_uq ON advance_offset (client_request_id) WHERE client_request_id IS NOT NULL;
CREATE UNIQUE INDEX branch_payment_client_request_uq ON branch_payment (client_request_id) WHERE client_request_id IS NOT NULL;
CREATE UNIQUE INDEX employee_shortage_client_request_uq ON employee_shortage (client_request_id) WHERE client_request_id IS NOT NULL;
