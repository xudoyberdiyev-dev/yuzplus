package uz.yuzplus;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Ilova haqiqiy PostgreSQL bilan ishga tushadi va Flyway migratsiyalari qo'llanadi. */
@SpringBootTest
@Import(TestcontainersConfig.class)
class ApplicationIT {

    @Autowired
    JdbcClient jdbc;

    @Test
    void contextStartsAndMigrationsApplied() {
        Integer tables = jdbc.sql("SELECT count(*) FROM information_schema.tables WHERE table_name = 'document_sequence'")
                .query(Integer.class)
                .single();
        assertThat(tables).isEqualTo(1);
    }

    @Test
    void quantityColumnsAreBigint() {
        // KS5-2: miqdor «kichik birlik»da (1 kg = 1000) — INTEGER qolmasin (qadoqdagi dona soni — miqdor emas)
        var narrow = jdbc.sql("""
                SELECT c.table_name || '.' || c.column_name FROM information_schema.columns c
                JOIN information_schema.tables t USING (table_schema, table_name)
                WHERE c.table_schema = current_schema() AND t.table_type = 'BASE TABLE' AND c.data_type IN ('integer', 'smallint')
                  AND (c.column_name ~ '(qty|quantity)' OR c.table_name = 'product_daily_sales')
                  AND c.column_name <> 'pack_qty' AND c.column_name !~ '_scale$'""")
                .query(String.class)
                .list();
        assertThat(narrow).isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM pg_proc WHERE proname = 'yuzplus_pds_add' "
                        + "AND pronamespace = current_schema()::regnamespace AND pg_get_function_arguments(oid) ~ 'p_sold bigint'").query(Integer.class).single())
                .isEqualTo(1);
    }
}
