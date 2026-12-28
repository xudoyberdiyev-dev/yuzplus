package uz.yuzplus.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import uz.yuzplus.TestcontainersConfig;

/** Partiya kaliti Java'da ({@link BatchKeys#key}) va bazada ({@code yuzplus_batch_key}, V207) har doim bir xil — har bir belgida. */
@SpringBootTest
@Import(TestcontainersConfig.class)
class BatchKeySqlParityIT {

    @Autowired
    JdbcClient jdbc;

    /** Barcha Unicode belgilari (surrogatlardan tashqari) alohida, harf / raqam orasida. */
    @Test
    void everyCodePointGivesSameKey() {
        List<String> diff = new ArrayList<>();
        int[] checked = {0};
        jdbc.sql("""
                SELECT c, yuzplus_batch_key('a' || chr(c) || '1') AS k FROM generate_series(1, 1114111) c
                WHERE c NOT BETWEEN 55296 AND 57343""")
                .query(rs -> {
                    int c = rs.getInt("c");
                    checked[0]++;
                    if (!BatchKeys.key("a" + Character.toString(c) + "1").equals(rs.getString("k")) && diff.size() < 50) {
                        diff.add("U+" + Integer.toHexString(c));
                    }
                });
        assertThat(checked[0]).isEqualTo(1_114_111 - 2048);
        assertThat(diff).isEmpty();
    }

    /** Birikmalar: birlashtiruvchi belgilar, NFC / NFD, maxsus bosh harflar, koʻrinmas belgilar, boʻsh joy va tire turlari aralash. */
    @Test
    void mixedStringsGiveSameKey() {
        String[] parts = {"a", "B", "7", "-", " ", "\t", "\n", "\u00A0", "\u2007", "\u3000", "\u200B", "\u200D", "\uFEFF", "\u00AD", "\u2013", "\u2212",
            "\u0301", "\u0308", "\u0306", "\u0345", "\u0327", "\u0438", "\u0435", "\u0432", "\u0456", "\u04CF", "\u03C2", "\u03B9", "\u00DF", "\u1E9E",
            "\u0149", "\u01F0", "\u0131", "\u0130", "i", "\uFB01", "\uFF21", "\u2116", "\u00B5", "\u212A", "\u1100", "\u1161", "\u11A8", "\uD801\uDC28", "x"};
        Random rnd = new Random(207);
        List<String> samples = new ArrayList<>(List.of("", "  ", "\u200B", "AB-123", "\u0410\u0412 123", "\u2116 12", "e\u0301", "\u00E9"));
        for (int i = 0; i < 4000; i++) {
            StringBuilder b = new StringBuilder();
            for (int n = 1 + rnd.nextInt(7); n > 0; n--) {
                b.append(parts[rnd.nextInt(parts.length)]);
            }
            samples.add(b.toString());
        }
        List<String> keys = jdbc.sql("SELECT yuzplus_batch_key(x) FROM unnest(CAST(:a AS text[])) WITH ORDINALITY t(x, n) ORDER BY n")
                .param("a", samples.toArray(String[]::new)).query(String.class).list();
        assertThat(keys).isEqualTo(samples.stream().map(BatchKeys::key).toList());
        assertThat(jdbc.sql("SELECT yuzplus_batch_key(NULL)").query(String.class).single()).isEqualTo(BatchKeys.key(null)).isEmpty();
        assertThat(BatchKeys.key("e\u0301")).isEqualTo(BatchKeys.key("\u00C9"));
    }

    /** Kalit ustun kollatsiyasiga / baza lokaliga bogʻliq emas ({@code upper()} «C» da kirillni oʻzgartirmaydi). */
    @Test
    void keyDoesNotDependOnCollation() {
        assertThat(jdbc.sql("SELECT yuzplus_batch_key(CAST(:s AS text) COLLATE \"C\")").param("s", "\u0434\u0436\u0430-i\u0131").query(String.class).single())
                .isEqualTo(BatchKeys.key("\u0434\u0436\u0430-i\u0131")).isEqualTo("\u0414\u0416A-II");
    }

    /** Bonus nomi kaliti ham bir xil (BQ trigger'i {@code yuzplus_batch_effective_key} bilan solishtiradi). */
    @Test
    void bonusKeyParity() {
        for (String s : List.of("X", "X-B", "x-\u0432", "X \u2013 b", "X-B-B", "-B", "")) {
            assertThat(jdbc.sql("SELECT yuzplus_batch_effective_key(:s, true)").param("s", s).query(String.class).single()).as(s)
                    .isEqualTo(BatchKeys.bonusKey(s));
            assertThat(jdbc.sql("SELECT yuzplus_batch_effective_key(:s, false)").param("s", s).query(String.class).single()).as(s)
                    .isEqualTo(BatchKeys.key(s));
        }
    }
}
