-- SA6-2: platforma auditi — «Natija» (Qoidalar «Audit jurnali»: Bajarildi · Rad etildi · Muvaffaqiyatsiz — tizim nosozligi).
-- Zanjir xeshi BUZILMASIN (P19: hash = SHA-256 [seq, vaqt, kim, amal, kompaniya, tafsilot, ip, prev_hash]):
--   * natija alohida yoziladigan ustun EMAS — tafsilot (details jsonb) ichidagi «result» kalitidan HISOBLANADIGAN ustun (STORED);
--   * kanonik formula oʻzgarmaydi — eski yozuvlar xeshi aynan oʻsha, tekshiruv eski va yangi yozuvlarda bir xil ishlaydi;
--   * natijani oʻzgartirish = tafsilotni oʻzgartirish → xesh mos kelmaydi → «Tekshiruvdan oʻtmadi» (natija ham himoyalangan).
-- Tafsilotda «result» boʻlmasa (SA6-2 dan oldingi yozuvlar): kirish/kod rad etilishi — 'denied', qolgani — 'done'.
-- Ustun hisoblanadigan — INSERT unga qiymat bermaydi (berilsa — xato); jadval qayta yoziladi, qator triggerlari ishlamaydi.

ALTER TABLE platform.platform_audit
    ADD COLUMN result VARCHAR(8) GENERATED ALWAYS AS (coalesce(details ->> 'result', CASE
        WHEN action IN ('platform.loginWrong', 'platform.loginPasswordWrong', 'platform.loginCodeWrong', 'platform.loginBackupWrong',
                        'platform.codeWrong', 'platform.loginLocked', 'platform.loginCodeLocked', 'platform.loginManyFailures',
                        'platform.totpSetupDenied') THEN 'denied'
        ELSE 'done' END)) STORED,
    ADD CONSTRAINT platform_audit_result_ck CHECK (result IN ('done', 'denied', 'failed'));

-- «Natija» va «Xodim» filtrlari (yangidan eskiga)
CREATE INDEX platform_audit_result_idx ON platform.platform_audit (result, id DESC) WHERE result <> 'done';
CREATE INDEX platform_audit_account_idx ON platform.platform_audit (account_id, id DESC);
