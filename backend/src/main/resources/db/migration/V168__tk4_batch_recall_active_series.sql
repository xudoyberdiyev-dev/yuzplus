-- TK-4/2 (tekshiruv): sotuvdan blok seriya boʻyicha (StockAvailability.NOT_RECALLED) — bir mahsulot seriyasida bitta faol
-- rekolkatsiya va blok soʻrovi uchun indeks.
CREATE UNIQUE INDEX batch_recall_active_series_uq ON batch_recall (product_id, upper(series)) WHERE status = 'ACTIVE';
