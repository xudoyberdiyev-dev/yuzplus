-- SA3-2: muddatdan 14 kun oʻtgan qarz uchun kompaniyani avtomatik toʻxtatish yozuvi (docs/v2/SA3-reja.md).
-- Bitta hisob-faktura uchun avto-toʻxtatish — koʻpi bilan bir marta (UNIQUE): vazifa ikki marta (yoki ikki nusxada) ishlasa ham bitta yozuv
-- va bitta audit; egasi/buxgalter qarz toʻlanmasdan qoʻlda qayta yoqsa — shu hisob-faktura uchun qayta toʻxtatilmaydi (keyingisi uchun — ha).
-- Qoʻshiladigan jurnal: yozuv oʻzgartirilmaydi va oʻchirilmaydi.

CREATE TABLE platform.billing_auto_suspend (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    company_id BIGINT        NOT NULL REFERENCES platform.company (id),
    invoice_id BIGINT        NOT NULL UNIQUE REFERENCES platform.billing_invoice (id),
    due_date   DATE          NOT NULL,
    debt       NUMERIC(18,2) NOT NULL CHECK (debt > 0),
    run_on     DATE          NOT NULL CHECK (run_on >= due_date + 14),
    created_at TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE INDEX billing_auto_suspend_company_idx ON platform.billing_auto_suspend (company_id);
COMMENT ON TABLE platform.billing_auto_suspend IS 'SA3-2: muddatdan 14 kun oʻtgan hisob-faktura sababli avto-toʻxtatish (bir hisob-faktura — bir marta)';

-- yozuv hisob-faktura kompaniyasiga tegishli boʻlsin
CREATE FUNCTION platform.billing_auto_suspend_check() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM platform.billing_invoice i WHERE i.id = NEW.invoice_id AND i.company_id = NEW.company_id
                   AND i.due_date = NEW.due_date) THEN
        RAISE EXCEPTION 'billing_auto_suspend: hisob-faktura % kompaniya % ga tegishli emas yoki muddat mos emas', NEW.invoice_id, NEW.company_id;
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER billing_auto_suspend_check BEFORE INSERT ON platform.billing_auto_suspend
    FOR EACH ROW EXECUTE FUNCTION platform.billing_auto_suspend_check();
CREATE TRIGGER billing_auto_suspend_append_only BEFORE UPDATE OR DELETE ON platform.billing_auto_suspend
    FOR EACH ROW EXECUTE FUNCTION platform.billing_append_only();
