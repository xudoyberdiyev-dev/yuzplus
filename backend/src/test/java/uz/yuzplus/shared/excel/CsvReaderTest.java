package uz.yuzplus.shared.excel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.gs1.MarkCodeFile;

class CsvReaderTest {

    private static InputStream csv(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8));
    }

    /** Tugamaydigan oqim: chegara oʻqish paytida ishlamasa — test tugamaydi / xotira tugaydi. */
    private static InputStream endless(String pattern) {
        byte[] p = pattern.getBytes(StandardCharsets.UTF_8);
        return new InputStream() {
            private int i;

            @Override
            public int read() {
                int b = p[i] & 0xFF;
                i = (i + 1) % p.length;
                return b;
            }
        };
    }

    private static void rejected(String code, InputStream in, int maxLines) {
        assertThatThrownBy(() -> CsvReader.rows(in, maxLines, 100))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    private static void tooLarge(InputStream in, int maxLines) {
        rejected("import.tooLarge", in, maxLines);
    }

    private static void textTooLong(InputStream in, int maxLines) {
        rejected("import.textTooLong", in, maxLines);
    }

    @Test
    void qatorlarBomAjratkichVaQoshtirnoq() {
        assertThat(CsvReader.rows(csv("\uFEFFNomi;Izoh\r\n\"A;\"\"B\"\"\"; x \r\n\"ikki\nqator\";'=1\r\r\n;;\n"), 100, 100))
                .containsExactly(List.of("Nomi", "Izoh"), List.of("A;\"B\"", "x"), List.of("ikki\nqator", "=1"));
        assertThat(CsvReader.rows(csv("a,b\n1,2"), 100, 100)).containsExactly(List.of("a", "b"), List.of("1", "2"));
        assertThat(CsvReader.rows(csv("a\tb\n1\t2"), 100, 100)).containsExactly(List.of("a", "b"), List.of("1", "2"));
    }

    @Test
    void qatorVaUstunChegarasidanKeyingisiOqilmaydi() throws IOException {
        assertThat(CsvReader.lines(csv("1\n2\n3\n4\n"), 2)).containsExactly("1", "2");
        assertThat(CsvReader.lines(endless("qator\n"), 3)).hasSize(3);
        assertThat(CsvReader.rows(csv("a;b;c;d\n1;2;3;4\n"), 10, 2)).containsExactly(List.of("a", "b"), List.of("1", "2"));
    }

    @Test
    void boshFayl() {
        assertThatThrownBy(() -> CsvReader.rows(csv(""), 10, 10))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("import.empty"));
    }

    @Test
    void uzunQatorOqishPaytidaRadEtiladi() {
        textTooLong(endless("a"), 100);
        textTooLong(endless(";"), 100);
    }

    @Test
    void hajmChegarasiOqishPaytida() {
        tooLarge(endless("Paratsetamol 500 mg;10\n"), Integer.MAX_VALUE);
    }

    /** Interfeysda «10 MB gacha»: 20 000 qatorli kirillcha fayl (≈ 8 MB) toʻliq oʻqiladi. */
    @Test
    void beshVaOnMbOrasidagiFaylOqiladi() {
        String row = "Парацетамол таблеткалари 500 мг №20;" + "Ишлаб чиқарувчи ва изоҳ ".repeat(8) + ";4780011675089;1250000,00\n";
        byte[] file = row.repeat(20_000).getBytes(StandardCharsets.UTF_8);
        assertThat(file.length).isBetween(5 * 1024 * 1024 + 1, CsvReader.MAX_BYTES);
        assertThat(CsvReader.rows(new ByteArrayInputStream(file), 20_051, 100)).hasSize(20_000)
                .allSatisfy(r -> assertThat(r).hasSize(4));
    }

    @Test
    void katakUzunligiVaSoniChegarasi() {
        textTooLong(csv("a;b\n\"" + "x".repeat(CsvReader.MAX_CELL_CHARS + 1) + "\";1\n"), 100);
        // yopilmagan qoʻshtirnoq — hamma qator bitta katakka yigʻiladi
        textTooLong(csv("a;b\n\"" + "uzun matn\n".repeat(CsvReader.MAX_CELL_CHARS / 5)), 100_000);
        String row = "1;".repeat(99) + "1\n";
        tooLarge(csv(row.repeat(CsvReader.MAX_CELLS / 100 + 1)), 20_000);
    }

    @Test
    void markirovkaMatnFayliHamCheklangan() {
        assertThatThrownBy(() -> MarkCodeFile.read("kodlar.txt", endless("a")))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("import.textTooLong"));
        assertThat(MarkCodeFile.read("kodlar.csv", csv("Markirovka kodi;GTIN\n0104780011675089217HTFlJLN7jbo3;4780011675089\n")))
                .singleElement().satisfies(c -> {
                    assertThat(c.code()).isEqualTo("0104780011675089217HTFlJLN7jbo3");
                    assertThat(c.gtin()).isEqualTo("4780011675089");
                });
    }

    /** CSV ham Excel bilan umumiy oʻrinlarni oladi: hammasi band boʻlsa — 429. */
    @Test
    void parallelFaylYuklashCsvUchunHamCheklangan() throws Exception {
        CountDownLatch held = new CountDownLatch(ExcelUploadGuard.MAX_PARALLEL);
        CountDownLatch release = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(ExcelUploadGuard.MAX_PARALLEL)) {
            try {
                for (int i = 0; i < ExcelUploadGuard.MAX_PARALLEL; i++) {
                    var company = ExcelUploadGuardTest.company(40 + i); // bitta kompaniyaga bitta oʻrin
                    pool.submit(() -> {
                        try (var _ = uz.yuzplus.shared.tenant.TenantContext.enter(company);
                                ExcelUploadGuard.Permit _ = ExcelUploadGuard.permit()) {
                            held.countDown();
                            return release.await(30, TimeUnit.SECONDS);
                        }
                    });
                }
                assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> CsvReader.rows(csv("a;b\n"), 10, 10)).isInstanceOfSatisfying(YuzplusException.class, e -> {
                    assertThat(e.code()).isEqualTo("import.busy");
                    assertThat(e.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                });
            } finally {
                release.countDown();
            }
        }
        assertThat(CsvReader.rows(csv("a;b\n"), 10, 10)).hasSize(1);
    }
}
