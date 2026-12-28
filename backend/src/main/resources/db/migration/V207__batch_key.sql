-- Partiya (seriya) raqamining solishtirish kaliti — Java dagi uz.yuzplus.inventory.BatchKeys.key bilan bir xil (IT tekshiradi):
-- NFKC, koʻrinmas / boshqaruv belgilari va boʻsh joylar olib tashlanadi, tire turlari «-», bosh harf, kirill / yunon oʻxshash
-- harflar → lotin. Rekolkatsiya, kirim takrori, sertifikat va BQ takrori shu kalit bilan solishtiradi («АВ 123» = «AB123»).
-- Oʻxshash harflar bosh harfga oʻtkazishdan OLDIN ham almashtiriladi — natija baza lokaliga (upper) bogʻliq boʻlmasin.
-- Orqaga mos: mavjud ustunlar oʻzgarmaydi; yangi ustunlar — hisoblanadigan (GENERATED), eski qatorlar ham avtomatik toʻladi.
CREATE FUNCTION yuzplus_batch_key(s TEXT) RETURNS TEXT LANGUAGE sql IMMUTABLE PARALLEL SAFE AS
$$
SELECT translate(
           upper(translate(
               regexp_replace(
                   regexp_replace(
                       regexp_replace(normalize(coalesce(s, ''), NFKC),
                           '[\u0001-\u001F\u007F-\u009F\u00AD\u0600-\u0605\u061C\u06DD\u070F\u0890\u0891\u08E2\u180E\u200B-\u200F\u202A-\u202E\u2060-\u2064\u2066-\u206F\uFE00-\uFE0F\uFEFF\uFFF9-\uFFFB]',
                           '', 'g'),
                       '[\u0009-\u000D\u0020\u0085\u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000]', '', 'g'),
                   '[\u002D\u058A\u05BE\u1400\u1806\u2010-\u2015\u2043\u2212\u2E17\u2E1A\u2E3A\u2E3B\u2E40\u2E5D\u301C\u3030\u30A0\uFE31\uFE32\uFE58\uFE63\uFF0D]',
                   '-', 'g'),
               U&'\0430\0432\0441\0435\043D\043A\043C\043E\0440\0442\0445\0443\0456\0458\0455\04AF\04CF\051B\051D\03B1\03B2\03B5\03B6\03B7\03B9\03BA\03BC\03BD\03BF\03C1\03C4\03C5\03C7',
               'ABCEHKMOPTXYIJSYIQWABEZHIKMNOPTYX')),
           U&'\0410\0412\0421\0415\041D\041A\041C\041E\0420\0422\0425\0423\0406\0408\0405\04AE\04C0\051A\051C\0391\0392\0395\0396\0397\0399\039A\039C\039D\039F\03A1\03A4\03A5\03A7',
           'ABCEHKMOPTXYIJSYIQWABEZHIKMNOPTYX')
$$;

-- BQ: omborda yaratiladigan partiya nomining kaliti — bonus qatorda «X» va «X-B» ikkalasi «X-B» (BatchNumbers.effectiveKey).
CREATE FUNCTION yuzplus_batch_effective_key(s TEXT, bonus BOOLEAN) RETURNS TEXT LANGUAGE sql IMMUTABLE PARALLEL SAFE AS
$$
SELECT CASE WHEN bonus AND right(yuzplus_batch_key(s), 2) <> '-B' THEN yuzplus_batch_key(s) || '-B' ELSE yuzplus_batch_key(s) END
$$;

ALTER TABLE batch ADD COLUMN number_key TEXT GENERATED ALWAYS AS (yuzplus_batch_key(number)) STORED;
CREATE INDEX batch_number_key_idx ON batch (product_id, number_key);

ALTER TABLE batch_recall ADD COLUMN series_key TEXT GENERATED ALWAYS AS (yuzplus_batch_key(series)) STORED;
CREATE INDEX batch_recall_series_key_idx ON batch_recall (product_id, series_key) WHERE status = 'ACTIVE';

-- BQ takroriga bazada himoya (ilova advisory lock bilan navbatga qoʻyadi; bu — ikkinchi qatlam): tovar BQ oʻtkazilganda shu
-- omborda shu mahsulot + partiya kaliti boshqa oʻtkazilgan BQ da boʻlmasin. Faqat yangi oʻtkazishlarda ishlaydi — mavjud
-- (avvalgi qoidalar bilan oʻtkazilgan) maʼlumotdagi takror migratsiyani yiqitmaydi.
CREATE FUNCTION yuzplus_opening_goods_unique() RETURNS trigger LANGUAGE plpgsql AS
$$
DECLARE
    dup TEXT;
BEGIN
    IF NEW.status = 'POSTED' AND OLD.status <> 'POSTED' THEN
        SELECT o.number || ' / ' || a.batch_number INTO dup
        FROM opening_balance_line a
        JOIN opening_balance_line b ON b.product_id = a.product_id
             AND yuzplus_batch_effective_key(b.batch_number, b.bonus) = yuzplus_batch_effective_key(a.batch_number, a.bonus)
        JOIN opening_balance o ON o.id = b.opening_id
        WHERE a.opening_id = NEW.id AND o.id <> NEW.id AND o.warehouse_id = NEW.warehouse_id AND o.status = 'POSTED'
        LIMIT 1;
        IF dup IS NOT NULL THEN
            RAISE EXCEPTION 'BQ partiyasi bu omborda allaqachon oʻtkazilgan: %', dup USING ERRCODE = 'unique_violation';
        END IF;
    END IF;
    RETURN NULL;
END
$$;

CREATE TRIGGER opening_balance_goods_unique AFTER UPDATE OF status ON opening_balance
    FOR EACH ROW EXECUTE FUNCTION yuzplus_opening_goods_unique();

-- Mahsulot birlashtirish qoʻriqchisi (V143): BEFORE trigger da hisoblanadigan ustun NEW da hali NULL — uni solishtirmaymiz
-- (u product_id emas, raqamdan hisoblanadi; raqam oʻzgarsa baribir farq chiqadi).
CREATE OR REPLACE FUNCTION yuzplus_merge_only_product_id() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF TG_OP <> 'UPDATE'
        OR (to_jsonb(NEW) - 'product_id' - 'number_key' - 'series_key') IS DISTINCT FROM (to_jsonb(OLD) - 'product_id' - 'number_key' - 'series_key') THEN
        RAISE EXCEPTION 'Birlashtirishda %: faqat mahsulot bogʻlamasi oʻzgaradi', TG_TABLE_NAME USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END;
$$;
