-- V2-M4-6 (1-qism): akt sverka eʼtirozi → «ochiq ish». Mijoz bilan akt «Farq bor» boʻlganda ish ochiladi: kim ochdi, qachon,
-- bizdagi va mijozdagi qoldiq, mijoz daʼvosi (izoh), dalil. Ish bir marta yopiladi: qoʻlda (natija matni majburiy) yoki akt
-- imzolanganda avtomatik. Yozuv oʻchirilmaydi; qarz (PartyLedger) bu yerda oʻzgarmaydi — bu nazorat qatlami.
CREATE TABLE recon_case (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    branch_id       BIGINT         NOT NULL REFERENCES branch (id),
    act_id          BIGINT         NOT NULL REFERENCES reconciliation_act (id),
    counterparty_id BIGINT         NOT NULL REFERENCES counterparty (id),
    our_balance     NUMERIC(18, 2) NOT NULL,
    their_balance   NUMERIC(18, 2) NOT NULL,
    claim           VARCHAR(500)   NOT NULL CHECK (btrim(claim) <> ''),
    evidence        VARCHAR(500)   CHECK (evidence IS NULL OR btrim(evidence) <> ''),
    status          VARCHAR(10)    NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'RESOLVED')),
    resolved_how    VARCHAR(10)    CHECK (resolved_how IN ('MANUAL', 'SIGNED')),
    resolution      VARCHAR(500)   CHECK (resolution IS NULL OR btrim(resolution) <> ''),
    opened_by       BIGINT         NOT NULL REFERENCES employee (id),
    opened_at       TIMESTAMPTZ    NOT NULL DEFAULT now(),
    resolved_by     BIGINT         REFERENCES employee (id),
    resolved_at     TIMESTAMPTZ,
    CHECK ((status = 'OPEN') = (resolved_at IS NULL)),
    CHECK (status = 'OPEN' OR (resolved_by IS NOT NULL AND resolved_how IS NOT NULL)),
    CHECK (resolved_how IS DISTINCT FROM 'MANUAL' OR resolution IS NOT NULL)
);
-- Bitta aktda bir vaqtda bitta ochiq ish
CREATE UNIQUE INDEX recon_case_open_uq ON recon_case (act_id) WHERE status = 'OPEN';
CREATE INDEX recon_case_branch_idx ON recon_case (branch_id, status, opened_at);

-- Faqat bitta oʻtish: OPEN → RESOLVED; boshqa ustunlar oʻzgarmaydi; oʻchirish yoʻq.
CREATE FUNCTION yuzplus_recon_case_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'recon_case: oʻchirilmaydi' USING ERRCODE = 'check_violation';
    END IF;
    IF OLD.status <> 'OPEN' OR NEW.status <> 'RESOLVED'
       OR NEW.branch_id <> OLD.branch_id OR NEW.act_id <> OLD.act_id OR NEW.counterparty_id <> OLD.counterparty_id
       OR NEW.our_balance <> OLD.our_balance OR NEW.their_balance <> OLD.their_balance OR NEW.claim <> OLD.claim
       OR NEW.evidence IS DISTINCT FROM OLD.evidence OR NEW.opened_by <> OLD.opened_by OR NEW.opened_at <> OLD.opened_at THEN
        RAISE EXCEPTION 'recon_case: ish bir marta yopiladi, yozuv oʻzgartirilmaydi' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER recon_case_guard BEFORE UPDATE OR DELETE ON recon_case
    FOR EACH ROW EXECUTE FUNCTION yuzplus_recon_case_guard();
