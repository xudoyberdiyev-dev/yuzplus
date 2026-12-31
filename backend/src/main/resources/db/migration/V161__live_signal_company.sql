-- SA0-4 (7a-2): jonli signal (pg_notify 'yuzplus_live') qaysi kompaniyadan kelgani — butun baza boʻyicha bitta kanal.
-- 1-kompaniya (public): payload oʻzgarmaydi «mavzu:filial» (1-reliz kodi ham ishlayveradi). Boshqa kompaniyalar:
-- «sxema|mavzu:filial» — eski kod uni notoʻgʻri mavzu deb tashlab yuboradi (xavfsiz), yangisi kompaniya boʻyicha yoʻnaltiradi.
CREATE OR REPLACE FUNCTION yuzplus_live_signal() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    PERFORM pg_notify('yuzplus_live', CASE WHEN TG_TABLE_SCHEMA = 'public' THEN '' ELSE TG_TABLE_SCHEMA || '|' END
        || TG_ARGV[0] || ':' || NEW.branch_id);
    RETURN NULL;
END
$$;

CREATE OR REPLACE FUNCTION yuzplus_order_child_live_signal() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    b BIGINT;
BEGIN
    SELECT branch_id INTO b FROM sales_order WHERE id = NEW.order_id;
    IF b IS NOT NULL THEN
        PERFORM pg_notify('yuzplus_live', CASE WHEN TG_TABLE_SCHEMA = 'public' THEN '' ELSE TG_TABLE_SCHEMA || '|' END
            || TG_ARGV[0] || ':' || b);
    END IF;
    RETURN NULL;
END
$$;

CREATE OR REPLACE FUNCTION yuzplus_trip_child_live_signal() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    b BIGINT;
BEGIN
    SELECT branch_id INTO b FROM trip WHERE id = NEW.trip_id;
    IF b IS NOT NULL THEN
        PERFORM pg_notify('yuzplus_live', CASE WHEN TG_TABLE_SCHEMA = 'public' THEN '' ELSE TG_TABLE_SCHEMA || '|' END
            || TG_ARGV[0] || ':' || b);
    END IF;
    RETURN NULL;
END
$$;
