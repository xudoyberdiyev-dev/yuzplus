-- SA6-1: platforma auditi — yaxlitlik zanjiri (Qoidalar «Audit jurnali»: yozuvni oʻzgartirib ham, oʻchirib ham boʻlmaydi,
-- har yozuvda «Oʻzgartirilmagan · tekshirildi» belgisi).
-- Har yozuv: seq (zanjirdagi oʻrni, uzluksiz 1, 2, 3 …), prev_hash (oldingi yozuv xeshi; birinchisida 64 ta «0»),
-- hash = SHA-256(kanonik JSON [seq, vaqt UTC, kim, amal, kompaniya, tafsilot, ip, prev_hash]).
-- Xesh BEFORE INSERT triggerida hisoblanadi — Java, test yoki SQL orqali qoʻshilgan har yozuv zanjirga tushadi.
-- Zanjir boshi — platform_audit_head (bitta qator: oxirgi seq va hash), yozuv bilan BITTA tranzaksiyada yangilanadi:
--   * parallel yozish: boshi qatori FOR UPDATE bilan qulflanadi (commit’gacha) — ikkinchi yozuvchi birinchisining commit’ini kutadi;
--   * oxirgi yozuvlar oʻchirilsa (trigger chetlab oʻtilsa) — boshi saqlab qolgan seq/hash bilan mos kelmaydi → aniqlanadi;
--   * SEQUENCE emas: u tranzaksiyaga boʻysunmaydi — bekor qilingan yozuv «yetishmayotgan yozuv» deb yolgʻon signal berardi.
-- Qulf kompaniya tuzisiz (yuzplus_lock_salt emas): zanjir butun platforma uchun bitta, kompaniyalar bitta boshni ishlatadi.
-- seq UNIQUE — REPEATABLE READ tranzaksiyada ham jim buzilmaydi, xato boʻlib chiqadi.

ALTER TABLE platform.platform_audit
    ADD COLUMN seq       BIGINT,
    ADD COLUMN prev_hash CHAR(64),
    ADD COLUMN hash      CHAR(64);

CREATE FUNCTION platform.audit_hash(p_seq BIGINT, p_at TIMESTAMPTZ, p_account BIGINT, p_action VARCHAR, p_company BIGINT,
                                    p_details JSONB, p_ip VARCHAR, p_prev CHAR(64))
    RETURNS CHAR(64) LANGUAGE sql STABLE AS $$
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
    CREATE TABLE platform.platform_audit_head (
        id   BOOLEAN  PRIMARY KEY DEFAULT true CHECK (id),
        seq  BIGINT   NOT NULL,
        hash CHAR(64) NOT NULL
    );
    INSERT INTO platform.platform_audit_head (seq, hash) VALUES (n, prev);
END
$$;

-- Boshi faqat bittaga oldinga yuradi; oʻchirib boʻlmaydi
CREATE FUNCTION platform.audit_head_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE' AND NEW.seq = OLD.seq + 1 AND NEW.id THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'platform_audit faqat qoʻshiladi';
END
$$;
CREATE TRIGGER platform_audit_head_guard BEFORE UPDATE OR DELETE ON platform.platform_audit_head
    FOR EACH ROW EXECUTE FUNCTION platform.audit_head_guard();
CREATE TRIGGER platform_audit_head_no_truncate BEFORE TRUNCATE ON platform.platform_audit_head
    FOR EACH STATEMENT EXECUTE FUNCTION platform.append_only();
CREATE TRIGGER platform_audit_head_no_insert BEFORE INSERT ON platform.platform_audit_head
    FOR EACH STATEMENT EXECUTE FUNCTION platform.append_only();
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
    SELECT h.seq, h.hash INTO STRICT last_seq, last_hash FROM platform.platform_audit_head h WHERE h.id FOR UPDATE;
    NEW.seq := last_seq + 1;
    NEW.prev_hash := last_hash;
    NEW.occurred_at := coalesce(NEW.occurred_at, now());
    NEW.details := coalesce(NEW.details, '{}'::jsonb);
    NEW.hash := platform.audit_hash(NEW.seq, NEW.occurred_at, NEW.account_id, NEW.action, NEW.company_id, NEW.details, NEW.ip,
                                    NEW.prev_hash);
    UPDATE platform.platform_audit_head SET seq = NEW.seq, hash = NEW.hash WHERE id;
    RETURN NEW;
END
$$;
CREATE TRIGGER platform_audit_chain BEFORE INSERT ON platform.platform_audit
    FOR EACH ROW EXECUTE FUNCTION platform.audit_chain();

-- TRUNCATE ham taqiqlanadi (UPDATE/DELETE — P2 dagi platform_audit_append_only)
CREATE TRIGGER platform_audit_no_truncate BEFORE TRUNCATE ON platform.platform_audit
    FOR EACH STATEMENT EXECUTE FUNCTION platform.append_only();

-- Zanjirni tekshirish: birinchi buzilgan yozuv (xesh mos emas, oldingi xesh bogʻlanmagan yoki seq uzilgan — oʻchirilgan yozuv);
-- tail_ok = false — oxirgi yozuv(lar) yetishmaydi yoki oxirgi yozuv zanjir boshi saqlagan xeshga mos emas.
CREATE FUNCTION platform.audit_chain_break()
    RETURNS TABLE (checked BIGINT, broken_id BIGINT, broken_seq BIGINT, last_seq BIGINT, head_seq BIGINT, tail_ok BOOLEAN)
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
        ORDER BY seq LIMIT 1),
    h AS (SELECT seq, hash FROM platform.platform_audit_head WHERE id)
    SELECT (SELECT count(*) FROM c), (SELECT id FROM b), (SELECT seq FROM b), (SELECT max(seq) FROM c), (SELECT seq FROM h),
           coalesce((SELECT h.seq = coalesce((SELECT max(seq) FROM c), 0)
                        AND h.hash = coalesce((SELECT c.hash FROM c ORDER BY c.seq DESC LIMIT 1), repeat('0', 64)) FROM h), false)
$$;
