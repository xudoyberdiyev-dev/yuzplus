-- SA0-2 (V2): xodim ↔ «100+ ID» hisobi (platform.account). FK yoʻq — hisob boshqa sxemada (platform).
-- Orqaga mos: NULL boʻlishi mumkin, eski kod ustunni bilmaydi (JPA validate — qoʻshimcha ustun xato emas).
ALTER TABLE employee ADD COLUMN account_id BIGINT;
CREATE UNIQUE INDEX employee_account_uq ON employee (account_id) WHERE account_id IS NOT NULL;
