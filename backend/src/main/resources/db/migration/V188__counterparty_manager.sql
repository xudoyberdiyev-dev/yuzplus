-- V2-M2 «Masʼul menejer» (egasi 23.12.2026 12:14): yangi rol EMAS — mijozdagi bitta «masʼul» maydoni (istalgan faol xodim).
-- Buyurtmaga YARATILGAN paytdagi masʼul yoziladi (keyin mijozda almashsa eski buyurtma oʻzgarmaydi). Masʼul boʻlmasa — NULL,
-- buyurtma toʻxtamaydi. Orqaga mos: ikkala ustun ham NULL boʻlishi mumkin, eski kod ularni bilmaydi.

ALTER TABLE counterparty
    ADD COLUMN manager_employee_id BIGINT REFERENCES employee (id);
CREATE INDEX counterparty_manager_idx ON counterparty (manager_employee_id) WHERE manager_employee_id IS NOT NULL;
COMMENT ON COLUMN counterparty.manager_employee_id IS 'V2-M2: mijozning masʼul menejeri (faol xodim; servisda tekshiriladi), NULL — masʼuli yoʻq';

ALTER TABLE sales_order
    ADD COLUMN manager_employee_id BIGINT REFERENCES employee (id);
CREATE INDEX sales_order_manager_idx ON sales_order (manager_employee_id, created_at DESC) WHERE manager_employee_id IS NOT NULL;
COMMENT ON COLUMN sales_order.manager_employee_id IS 'V2-M2: buyurtma yaratilgan (yoki qoralamada mijoz almashgan) paytdagi mijoz masʼuli — keyin oʻzgarmaydi';

-- Barcha yaratish yoʻllari (operator, agent ilovasi, import) uchun bitta joy: masʼul baza triggerida yoziladi.
-- Qoralamada mijoz almashsa — yangi mijozning masʼuli (tasdiqlangandan keyin mijozni almashtirish sales_order_locked bilan taqiqlangan).
CREATE FUNCTION yuzplus_sales_order_manager_snapshot() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    -- INSERT: har doim mijozdan (soʻrovda berilgan qiymat eʼtiborsiz)
    IF TG_OP = 'INSERT' THEN
        NEW.manager_employee_id := (SELECT c.manager_employee_id FROM counterparty c WHERE c.id = NEW.customer_id);
    ELSIF NEW.customer_id IS DISTINCT FROM OLD.customer_id THEN
        NEW.manager_employee_id := (SELECT c.manager_employee_id FROM counterparty c WHERE c.id = NEW.customer_id);
    ELSE
        NEW.manager_employee_id := OLD.manager_employee_id;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER sales_order_manager_snapshot BEFORE INSERT OR UPDATE ON sales_order
    FOR EACH ROW EXECUTE FUNCTION yuzplus_sales_order_manager_snapshot();
