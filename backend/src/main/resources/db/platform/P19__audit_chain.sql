-- SA6-1: platforma auditi — yaxlitlik zanjiri (Qoidalar «Audit jurnali»: yozuvni oʻzgartirib ham, oʻchirib ham boʻlmaydi,
-- har yozuvda «Oʻzgartirilmagan · tekshirildi» belgisi).
-- Har yozuv: seq (zanjirdagi oʻrni, uzluksiz 1, 2, 3 …), prev_hash (oldingi yozuv xeshi; birinchisida 64 ta «0»),
-- hash = SHA-256(kanonik JSON [seq, vaqt UTC, kim, amal, kompaniya, tafsilot, ip, prev_hash]).
-- Xesh BEFORE INSERT triggerida hisoblanadi — Java, test yoki SQL orqali qoʻshilgan har yozuv zanjirga tushadi.
-- Parallel yozish: tranzaksiya darajasidagi advisory qulf (commit’gacha ushlanadi) — ikkinchi yozuvchi birinchisining
-- commit’ini kutadi va uni oldingi yozuv sifatida koʻradi; seq UNIQUE — har qanday xato zanjir buzilishi emas, xato boʻlib chiqadi.

ALTER TABLE platform.platform_audit
    ADD COLUMN seq       BIGINT,
    ADD COLUMN prev_hash CHAR(64),
    ADD COLUMN hash      CHAR(64);

CREATE FUNCTION platform.audit_hash(p_seq BIGINT, p_at TIMESTAMPTZ, p_account BIGINT, p_action VARCHAR, p_company BIGINT,
                                    p_details JSONB, p_ip VARCHAR, p_prev CHAR(64))
    RETURNS CHAR(64) LANGUAGE sql IMMUTABLE AS $$
    SELECT encode(sha256(convert_to(jsonb_build_array(
            p_seq,
            to_char(p_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
            p_account, p_action, p_company, p_details, p_ip, p_prev)::text, 'UTF8')), 'hex')
$$;

-- Mavjud yozuvlar — id tartibida zanjirga ulanadi (faqat shu migratsiyada; append-only trigger vaqtincha oʻchiriladi)
ALTER TABLE platform.platform_audit DISABLE TRIGGER platform_audit_append_only;
DO $$
DECLARE
    r    RECORD;
    n    BIGINT := 0;
    prev CHAR(64) := repeat('0', 64);
    h    CHAR(64);
BEGIN
    FOR r IN SELECT * FROM platform.platform_audit ORDER BY id LOOP
        n := n + 1;
        h := platform.audit_hash(n, r.occurred_at, r.account_id, r.action, r.company_id, r.details, r.ip, prev);
        UPDATE platform.platform_audit SET seq = n, prev_hash = prev, hash = h WHERE id = r.id;
        prev := h;
    END LOOP;
END
$$;
ALTER TABLE platform.platform_audit ENABLE TRIGGER platform_audit_append_only;

ALTER TABLE platform.platform_audit
    ALTER COLUMN seq SET NOT NULL,
    ALTER COLUMN prev_hash SET NOT NULL,
    ALTER COLUMN hash SET NOT NULL,
    ADD CONSTRAINT platform_audit_seq_uq UNIQUE (seq);

CREATE FUNCTION platform.audit_chain() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    last_seq  BIGINT;
    last_hash CHAR(64);
BEGIN
    -- 'yuzplus:platform_audit' qulfi — faqat shu yerda ishlatiladi
    PERFORM pg_advisory_xact_lock(hashtext('yuzplus:platform_audit'));
    SELECT a.seq, a.hash INTO last_seq, last_hash FROM platform.platform_audit a ORDER BY a.seq DESC LIMIT 1;
    NEW.seq := coalesce(last_seq, 0) + 1;
    NEW.prev_hash := coalesce(last_hash, repeat('0', 64));
    NEW.occurred_at := coalesce(NEW.occurred_at, now());
    NEW.details := coalesce(NEW.details, '{}'::jsonb);
    NEW.hash := platform.audit_hash(NEW.seq, NEW.occurred_at, NEW.account_id, NEW.action, NEW.company_id, NEW.details, NEW.ip,
                                    NEW.prev_hash);
    RETURN NEW;
END
$$;
CREATE TRIGGER platform_audit_chain BEFORE INSERT ON platform.platform_audit
    FOR EACH ROW EXECUTE FUNCTION platform.audit_chain();

-- TRUNCATE ham taqiqlanadi (UPDATE/DELETE — P2 dagi platform_audit_append_only)
CREATE TRIGGER platform_audit_no_truncate BEFORE TRUNCATE ON platform.platform_audit
    FOR EACH STATEMENT EXECUTE FUNCTION platform.append_only();

-- Zanjirni tekshirish: birinchi buzilgan yozuv (xesh mos emas, oldingi xesh bogʻlanmagan yoki seq uzilgan — oʻchirilgan yozuv)
CREATE FUNCTION platform.audit_chain_break() RETURNS TABLE (checked BIGINT, broken_id BIGINT, broken_seq BIGINT, last_seq BIGINT)
    LANGUAGE sql STABLE AS $$
    WITH c AS (
        SELECT a.id, a.seq, a.hash, a.prev_hash,
               lag(a.hash) OVER (ORDER BY a.seq) AS lh,
               lag(a.seq) OVER (ORDER BY a.seq) AS ls,
               platform.audit_hash(a.seq, a.occurred_at, a.account_id, a.action, a.company_id, a.details, a.ip, a.prev_hash) AS calc
        FROM platform.platform_audit a),
    b AS (
        SELECT id, seq FROM c
        WHERE hash <> calc
           OR prev_hash <> coalesce(lh, repeat('0', 64))
           OR seq <> coalesce(ls, 0) + 1
        ORDER BY seq LIMIT 1)
    SELECT (SELECT count(*) FROM c), (SELECT id FROM b), (SELECT seq FROM b), (SELECT max(seq) FROM c)
$$;
