-- Partiya (seriya) raqamining solishtirish kaliti — Java dagi uz.yuzplus.inventory.BatchKeys.key bilan bir xil (BatchKeySqlParityIT
-- har bir belgida tekshiradi): NFKC, koʻrinmas / boshqaruv belgilari va boʻsh joylar olib tashlanadi, tire turlari «-», bosh harf,
-- kirill / yunon oʻxshash harflar → lotin. Rekolkatsiya, kirim takrori, sertifikat va BQ takrori shu kalit bilan solishtiradi
-- («АВ 123» = «AB123»).
-- upper() ATAYLAB ishlatilmaydi: u baza lokaliga bogʻliq (C da kirill oʻzgarmaydi) va Java dan farq qiladi (ß, ŉ …). Bosh harf —
-- aniq jadval: lotin (U+0061–017F), yunon (U+0370–03FF), kirill (U+0400–052F); oʻxshash harf shu jadvalda darhol lotinga oʻtadi.
-- Orqaga mos: mavjud ustunlar oʻzgarmaydi; yangi ustunlar — hisoblanadigan (GENERATED), eski qatorlar ham avtomatik toʻladi.
CREATE FUNCTION yuzplus_batch_key(s TEXT) RETURNS TEXT LANGUAGE sql IMMUTABLE PARALLEL SAFE AS
$$
SELECT translate(
           regexp_replace(
               regexp_replace(
                   regexp_replace(normalize(coalesce(s, '') COLLATE "C", NFKC),
                       '[\u0001-\u001F\u007F-\u009F\u00AD\u0600-\u0605\u061C\u06DD\u070F\u0890\u0891\u08E2\u180E\u200B-\u200F\u202A-\u202E\u2060-\u2064\u2066-\u206F\uFE00-\uFE0F\uFEFF\uFFF9-\uFFFB]',
                       '', 'g'),
                   '[\u0009-\u000D\u0020\u0085\u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000]', '', 'g'),
               '[\u002D\u058A\u05BE\u1400\u1806\u2010-\u2015\u2043\u2212\u2E17\u2E1A\u2E3A\u2E3B\u2E40\u2E5D\u301C\u3030\u30A0\uFE31\uFE32\uFE58\uFE63\uFF0D]',
               '-', 'g'),
           U&'\0061\0062\0063\0064\0065\0066\0067\0068\0069\006A\006B\006C\006D\006E\006F\0070\0071\0072\0073\0074\0075\0076'
                '\0077\0078\0079\007A\00E0\00E1\00E2\00E3\00E4\00E5\00E6\00E7\00E8\00E9\00EA\00EB\00EC\00ED\00EE\00EF\00F0\00F1'
                '\00F2\00F3\00F4\00F5\00F6\00F8\00F9\00FA\00FB\00FC\00FD\00FE\00FF\0101\0103\0105\0107\0109\010B\010D\010F\0111'
                '\0113\0115\0117\0119\011B\011D\011F\0121\0123\0125\0127\0129\012B\012D\012F\0131\0133\0135\0137\013A\013C\013E'
                '\0140\0142\0144\0146\0148\014B\014D\014F\0151\0153\0155\0157\0159\015B\015D\015F\0161\0163\0165\0167\0169\016B'
                '\016D\016F\0171\0173\0175\0177\017A\017C\017E\017F\0371\0373\0377\037B\037C\037D\0391\0392\0395\0396\0397\0399'
                '\039A\039C\039D\039F\03A1\03A4\03A5\03A7\03AC\03AD\03AE\03AF\03B1\03B2\03B3\03B4\03B5\03B6\03B7\03B8\03B9\03BA'
                '\03BB\03BC\03BD\03BE\03BF\03C0\03C1\03C2\03C3\03C4\03C5\03C6\03C7\03C8\03C9\03CA\03CB\03CC\03CD\03CE\03D0\03D1'
                '\03D5\03D6\03D7\03D9\03DB\03DD\03DF\03E1\03E3\03E5\03E7\03E9\03EB\03ED\03EF\03F0\03F1\03F2\03F3\03F5\03F8\03FB'
                '\0405\0406\0408\0410\0412\0415\041A\041C\041D\041E\0420\0421\0422\0423\0425\0430\0431\0432\0433\0434\0435\0436'
                '\0437\0438\0439\043A\043B\043C\043D\043E\043F\0440\0441\0442\0443\0444\0445\0446\0447\0448\0449\044A\044B\044C'
                '\044D\044E\044F\0450\0451\0452\0453\0454\0455\0456\0457\0458\0459\045A\045B\045C\045D\045E\045F\0461\0463\0465'
                '\0467\0469\046B\046D\046F\0471\0473\0475\0477\0479\047B\047D\047F\0481\048B\048D\048F\0491\0493\0495\0497\0499'
                '\049B\049D\049F\04A1\04A3\04A5\04A7\04A9\04AB\04AD\04AE\04AF\04B1\04B3\04B5\04B7\04B9\04BB\04BD\04BF\04C0\04C2'
                '\04C4\04C6\04C8\04CA\04CC\04CE\04CF\04D1\04D3\04D5\04D7\04D9\04DB\04DD\04DF\04E1\04E3\04E5\04E7\04E9\04EB\04ED'
                '\04EF\04F1\04F3\04F5\04F7\04F9\04FB\04FD\04FF\0501\0503\0505\0507\0509\050B\050D\050F\0511\0513\0515\0517\0519'
                '\051A\051B\051C\051D\051F\0521\0523\0525\0527\0529\052B\052D\052F',
           U&'\0041\0042\0043\0044\0045\0046\0047\0048\0049\004A\004B\004C\004D\004E\004F\0050\0051\0052\0053\0054\0055\0056'
                '\0057\0058\0059\005A\00C0\00C1\00C2\00C3\00C4\00C5\00C6\00C7\00C8\00C9\00CA\00CB\00CC\00CD\00CE\00CF\00D0\00D1'
                '\00D2\00D3\00D4\00D5\00D6\00D8\00D9\00DA\00DB\00DC\00DD\00DE\0178\0100\0102\0104\0106\0108\010A\010C\010E\0110'
                '\0112\0114\0116\0118\011A\011C\011E\0120\0122\0124\0126\0128\012A\012C\012E\0049\0132\0134\0136\0139\013B\013D'
                '\013F\0141\0143\0145\0147\014A\014C\014E\0150\0152\0154\0156\0158\015A\015C\015E\0160\0162\0164\0166\0168\016A'
                '\016C\016E\0170\0172\0174\0176\0179\017B\017D\0053\0370\0372\0376\03FD\03FE\03FF\0041\0042\0045\005A\0048\0049'
                '\004B\004D\004E\004F\0050\0054\0059\0058\0386\0388\0389\038A\0041\0042\0393\0394\0045\005A\0048\0398\0049\004B'
                '\039B\004D\004E\039E\004F\03A0\0050\03A3\03A3\0054\0059\03A6\0058\03A8\03A9\03AA\03AB\038C\038E\038F\0042\0398'
                '\03A6\03A0\03CF\03D8\03DA\03DC\03DE\03E0\03E2\03E4\03E6\03E8\03EA\03EC\03EE\004B\0050\03F9\037F\0045\03F7\03FA'
                '\0053\0049\004A\0041\0042\0045\004B\004D\0048\004F\0050\0043\0054\0059\0058\0041\0411\0042\0413\0414\0045\0416'
                '\0417\0418\0419\004B\041B\004D\0048\004F\041F\0050\0043\0054\0059\0424\0058\0426\0427\0428\0429\042A\042B\042C'
                '\042D\042E\042F\0400\0401\0402\0403\0404\0053\0049\0407\004A\0409\040A\040B\040C\040D\040E\040F\0460\0462\0464'
                '\0466\0468\046A\046C\046E\0470\0472\0474\0476\0478\047A\047C\047E\0480\048A\048C\048E\0490\0492\0494\0496\0498'
                '\049A\049C\049E\04A0\04A2\04A4\04A6\04A8\04AA\04AC\0059\0059\04B0\04B2\04B4\04B6\04B8\04BA\04BC\04BE\0049\04C1'
                '\04C3\04C5\04C7\04C9\04CB\04CD\0049\04D0\04D2\04D4\04D6\04D8\04DA\04DC\04DE\04E0\04E2\04E4\04E6\04E8\04EA\04EC'
                '\04EE\04F0\04F2\04F4\04F6\04F8\04FA\04FC\04FE\0500\0502\0504\0506\0508\050A\050C\050E\0510\0512\0514\0516\0518'
                '\0051\0051\0057\0057\051E\0520\0522\0524\0526\0528\052A\052C\052E')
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

-- BQ takroriga bazada himoya (ikkinchi qatlam): tovar BQ oʻtkazilganda shu omborda shu mahsulot + partiya kaliti boshqa OʻTKAZILGAN
-- BQ da boʻlmasin. Oʻtkazilgan hujjatda ikki kalit band: qatordagi (eski) raqam va ombor partiyasining hozirgi raqami («Partiya
-- tahriri» dan keyin) — ilovadagi tekshiruv bilan bir xil. DIQQAT: trigger parallel holatdan OʻZI himoya qilmaydi — bir vaqtdagi ikki tranzaksiya bir-birining hali
-- yakunlanmagan qatorini koʻrmaydi. Parallel oʻtkazishni ilova navbatga qoʻyadi (OpeningBalances dagi qulf); trigger esa ilova
-- tekshiruvini chetlab oʻtgan ketma-ket oʻtkazishni ushlaydi. Faqat yangi oʻtkazishlarda ishlaydi — mavjud (avvalgi qoidalar bilan
-- oʻtkazilgan) maʼlumotdagi takror migratsiyani yiqitmaydi.
CREATE FUNCTION yuzplus_opening_goods_unique() RETURNS trigger LANGUAGE plpgsql AS
$$
DECLARE
    dup TEXT;
BEGIN
    IF NEW.status = 'POSTED' AND OLD.status <> 'POSTED' THEN
        SELECT o.number || ' / ' || a.batch_number INTO dup
        FROM opening_balance_line a
        JOIN opening_balance_line b ON b.product_id = a.product_id
        JOIN opening_balance o ON o.id = b.opening_id
        LEFT JOIN batch s ON s.id = b.batch_id
        WHERE a.opening_id = NEW.id AND o.id <> NEW.id AND o.warehouse_id = NEW.warehouse_id AND o.status = 'POSTED'
          AND yuzplus_batch_effective_key(a.batch_number, a.bonus)
              IN (yuzplus_batch_effective_key(b.batch_number, b.bonus), yuzplus_batch_effective_key(s.number, b.bonus))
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
