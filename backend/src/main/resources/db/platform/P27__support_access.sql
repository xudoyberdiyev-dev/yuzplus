-- SA5-2: «Kompaniya nomidan kirish» (egasi qarori 27.12.2026 #7): faqat kompaniya ruxsati bilan, 1 soatga; muddat tugasa — oʻzi yopiladi;
-- har harakat auditda.
--   support_access_grant — kompaniya Direktori yoki Bosh administratori bergan ruxsat (1 soat; erta bekor qilish mumkin; bir vaqtda bittasi).
--   support_session      — platforma xodimining shu ruxsat boʻyicha kirishi: bir martalik token (bazada faqat SHA-256 xeshi, 2 daqiqa) →
--                          alohida kompaniya seansi (faqat koʻrish). Seans ruxsat muddati tugaganda / bekor qilinganda yopiladi.

CREATE TABLE platform.support_access_grant (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    company_id       BIGINT       NOT NULL REFERENCES platform.company (id),
    granted_by       BIGINT       NOT NULL, -- kompaniya xodimi (employee.id, kompaniya sxemasida)
    granted_by_name  VARCHAR(200) NOT NULL,
    granted_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at       TIMESTAMPTZ  NOT NULL,
    revoked_at       TIMESTAMPTZ,
    revoked_by       BIGINT,
    revoked_by_name  VARCHAR(200),
    CHECK (expires_at > granted_at AND expires_at <= granted_at + interval '1 hour'),
    CHECK ((revoked_at IS NULL) = (revoked_by_name IS NULL))
);
CREATE INDEX support_access_grant_company_idx ON platform.support_access_grant (company_id, id DESC);
COMMENT ON TABLE platform.support_access_grant IS 'SA5-2: kompaniya bergan «Yordam xizmatiga kirish ruxsati» (1 soat)';

CREATE TABLE platform.support_session (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    grant_id         BIGINT       NOT NULL REFERENCES platform.support_access_grant (id),
    company_id       BIGINT       NOT NULL REFERENCES platform.company (id),
    account_id       BIGINT       NOT NULL REFERENCES platform.account (id),
    admin_name       VARCHAR(200) NOT NULL,
    reason           VARCHAR(500) NOT NULL CHECK (btrim(reason) <> ''),
    ticket_id        BIGINT       REFERENCES platform.support_ticket (id),
    token_hash       VARCHAR(64)  UNIQUE,
    token_expires_at TIMESTAMPTZ  NOT NULL,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    started_at       TIMESTAMPTZ,
    last_seen_at     TIMESTAMPTZ,
    ended_at         TIMESTAMPTZ,
    -- LOGOUT (chiqish), EXPIRED (ruxsat muddati), REVOKED (kompaniya bekor qildi), STAFF (xodim bloklandi / ruxsati olindi),
    -- UNUSED (token ishlatilmadi), COMPANY (kompaniya toʻxtatildi), REPLACED (shu brauzerda yangi seans), FEATURE_OFF (kompaniya
    -- funksiyani oʻchirdi), GRANTER (ruxsat bergan xodim bloklandi / roli oʻzgardi), IDLE (30 daqiqa harakatsizlik)
    end_reason       VARCHAR(16)  CHECK (end_reason IN ('LOGOUT', 'EXPIRED', 'REVOKED', 'STAFF', 'UNUSED', 'COMPANY', 'REPLACED', 'FEATURE_OFF', 'GRANTER', 'IDLE')),
    request_count    INT          NOT NULL DEFAULT 0,
    denied_count     INT          NOT NULL DEFAULT 0,
    ip               VARCHAR(64),
    CHECK ((ended_at IS NULL) = (end_reason IS NULL)),
    CHECK (started_at IS NULL OR token_hash IS NULL)
);
CREATE INDEX support_session_company_idx ON platform.support_session (company_id, id DESC);
CREATE INDEX support_session_grant_idx ON platform.support_session (grant_id) WHERE ended_at IS NULL;
COMMENT ON TABLE platform.support_session IS 'SA5-2: kompaniya nomidan kirish seanslari (faqat koʻrish)';
