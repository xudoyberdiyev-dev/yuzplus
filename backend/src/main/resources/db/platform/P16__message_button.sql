-- SA4-2 (kichik): Telegram xabarining inline tugmasi (dizayn 12b «Tugma matni · ixtiyoriy», «Tugma havolasi»). Faqat Telegram kanalida;
-- matn uch tilda (uz-Cyrl NULL — lotinchadan avtomatik), havola — https:// yoki shablon oʻzgaruvchisi bilan boshlanadi (masalan {tolov_havolasi}).
-- Hammasi NULL — tugmasiz (standart). Orqaga mos: eski kod yangi ustunlarni oʻqimaydi.

ALTER TABLE platform.message_template_text
    ADD COLUMN button_text_latn VARCHAR(40)  CHECK (btrim(button_text_latn) <> ''),
    ADD COLUMN button_text_cyrl VARCHAR(40)  CHECK (btrim(button_text_cyrl) <> ''),
    ADD COLUMN button_text_ru   VARCHAR(40)  CHECK (btrim(button_text_ru) <> ''),
    ADD COLUMN button_url       VARCHAR(500) CHECK (btrim(button_url) <> ''),
    ADD CONSTRAINT message_template_text_button_telegram
        CHECK (channel = 'TELEGRAM' OR (button_text_latn IS NULL AND button_text_cyrl IS NULL AND button_text_ru IS NULL AND button_url IS NULL)),
    -- tugma toʻliq: havola + oʻzbekcha va ruscha matn birga
    ADD CONSTRAINT message_template_text_button_complete
        CHECK ((button_url IS NULL) = (button_text_latn IS NULL) AND (button_url IS NULL) = (button_text_ru IS NULL)
               AND (button_url IS NOT NULL OR button_text_cyrl IS NULL));
COMMENT ON COLUMN platform.message_template_text.button_url IS 'SA4: Telegram tugmasi havolasi (oʻzgaruvchili boʻlishi mumkin); NULL — tugmasiz';
