\pset format unaligned
\pset fieldsep ' | '
\echo PGSTAT_TABLES relname | n_live_tup | seq_scan | seq_tup_read | idx_scan | size
SELECT 'PGSTAT_T', relname, n_live_tup, seq_scan, seq_tup_read, coalesce(idx_scan,0), pg_size_pretty(pg_total_relation_size(relid))
FROM pg_stat_user_tables ORDER BY seq_tup_read DESC LIMIT 40;
\echo PGSTAT_UNUSED_INDEXES
SELECT 'PGSTAT_UI', relname, indexrelname, idx_scan, pg_size_pretty(pg_relation_size(indexrelid))
FROM pg_stat_user_indexes WHERE idx_scan = 0 ORDER BY pg_relation_size(indexrelid) DESC LIMIT 40;
SELECT 'PGSTAT_DB', pg_size_pretty(pg_database_size(current_database())), (SELECT count(*) FROM pg_stat_user_tables), (SELECT count(*) FROM pg_stat_user_indexes);
