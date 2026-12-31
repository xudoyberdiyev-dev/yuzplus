-- INT-0 (V2): «Integratsiyalar» asosi — tashqi xizmatga ulanish (Asl Belgisi; Didox hozircha «tez kunda») va `integrations.manage` ruxsati.
-- Kompaniya sxemasida (kompaniyalar sxema bilan ajraladi). Filial boʻyicha: har filial alohida yuridik shaxs (branch.tin),
-- Asl Belgisi kaliti STIR’ga bogʻlangan — shuning uchun bitta filial × bitta provayder = bitta ulanish.
-- Kalit AES-256-GCM bilan shifrlangan (master-kalit faqat env’da: YUZPLUS_INTEGRATION_MASTER_KEY); ochiq matni hech qayerda saqlanmaydi.
-- Orqaga mos: faqat yangi jadval va yangi ruxsat qatori.

CREATE TABLE integration_connection (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    branch_id       BIGINT       NOT NULL REFERENCES branch (id),
    provider        VARCHAR(32)  NOT NULL CHECK (provider IN ('ASL_BELGISI', 'DIDOX')),
    status          VARCHAR(16)  NOT NULL DEFAULT 'NOT_CONNECTED' CHECK (status IN ('NOT_CONNECTED', 'CONNECTED', 'ERROR')),
    key_cipher      BYTEA,
    key_last4       VARCHAR(4),
    key_expires_at  TIMESTAMPTZ,
    last_checked_at TIMESTAMPTZ,
    last_error      VARCHAR(500),
    connected_by    BIGINT       REFERENCES employee (id),
    connected_at    TIMESTAMPTZ,
    updated_by      BIGINT       REFERENCES employee (id),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version         BIGINT       NOT NULL DEFAULT 0,
    UNIQUE (branch_id, provider),
    -- kalit va uning oxirgi 4 belgisi birga boʻladi; ulanmagan boʻlsa kalit yoʻq
    CHECK ((key_cipher IS NULL) = (key_last4 IS NULL)),
    CHECK ((status = 'NOT_CONNECTED') = (key_cipher IS NULL)),
    -- versiya (1) + nonce (12) + kamida 1 bayt matn + GCM teg (16)
    CHECK (key_cipher IS NULL OR octet_length(key_cipher) >= 30)
);

COMMENT ON TABLE integration_connection IS 'INT-0: filialning tashqi xizmatga ulanishi (Asl Belgisi, Didox) — holat, shifrlangan kalit, oxirgi tekshiruv';
COMMENT ON COLUMN integration_connection.key_cipher IS 'AES-256-GCM: 1 bayt versiya + 12 bayt nonce + shifrmatn+teg; master-kalit env’da. API’da hech qachon qaytmaydi';
COMMENT ON COLUMN integration_connection.key_last4 IS 'Kalitning oxirgi 4 belgisi — faqat koʻrsatish uchun («•••• 1234»)';

-- Ruxsat: standart — Direktor va Bosh administrator (INT-reja 3-boʻlim: «Faqat Direktor / Bosh admin»)
INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('integrations.manage', 'settings', 'Integratsiyalar: Asl Belgisi / Didox kalitini ulash, tekshirish, uzish', 'admin', 'special', 'settings');

INSERT INTO role_permission (role_id, permission_key)
SELECT r.id, 'integrations.manage' FROM role r WHERE r.code IN ('DIRECTOR', 'ADMIN')
ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT r.id, 'integrations.manage' FROM role r WHERE r.code IN ('DIRECTOR', 'ADMIN')
ON CONFLICT DO NOTHING;

UPDATE role SET perm_version = perm_version + 1
WHERE id IN (SELECT role_id FROM role_permission WHERE permission_key = 'integrations.manage');
