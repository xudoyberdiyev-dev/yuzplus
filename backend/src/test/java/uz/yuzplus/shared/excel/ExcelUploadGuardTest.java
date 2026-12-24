package uz.yuzplus.shared.excel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import uz.yuzplus.shared.error.YuzplusException;

class ExcelUploadGuardTest {

    @Test
    void oddiyXlsxOtadiVaPoiOqiydi() throws IOException {
        byte[] xlsx;
        try (XSSFWorkbook wb = new XSSFWorkbook();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            wb.createSheet("A").createRow(0).createCell(0).setCellValue("Paratsetamol");
            wb.write(out);
            xlsx = out.toByteArray();
        }
        try (Workbook wb = WorkbookFactory.create(ExcelUploadGuard.check(new ByteArrayInputStream(xlsx)))) {
            assertThat(wb.getSheetAt(0).getRow(0).getCell(0).getStringCellValue()).isEqualTo("Paratsetamol");
        }
    }

    @Test
    void zipBolmaganFaylOzgarmaydi() throws IOException {
        byte[] csv = "kod;nomi\n1;Analgin\n".getBytes(StandardCharsets.UTF_8);
        assertThat(ExcelUploadGuard.check(new ByteArrayInputStream(csv)).readAllBytes()).isEqualTo(csv);
    }

    @Test
    void ochilganHajmiKattaFaylRadEtiladi() throws IOException {
        // 26 MB nol — siqilganda ~26 KB («zip bomba» yoki 2 mln qatorli varaq kabi)
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("xl/worksheets/sheet1.xml"));
            byte[] chunk = new byte[1024 * 1024];
            for (int i = 0; i < 26; i++) {
                zip.write(chunk);
            }
            zip.closeEntry();
        }
        byte[] data = bytes.toByteArray();
        assertThat(data.length).isLessThan(1024 * 1024);

        assertThatThrownBy(() -> ExcelUploadGuard.check(new ByteArrayInputStream(data)))
                .isInstanceOfSatisfying(YuzplusException.class, e -> {
                    assertThat(e.code()).isEqualTo("import.tooLarge");
                    assertThat(e.args()).containsExactly(25L);
                });
    }

    @Test
    void yozuvlarSoniKopBolsaRadEtiladi() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (int i = 0; i <= ExcelUploadGuard.MAX_ENTRIES; i++) {
                zip.putNextEntry(new ZipEntry("x/" + i));
                zip.closeEntry();
            }
        }
        byte[] data = bytes.toByteArray();
        assertThatThrownBy(() -> ExcelUploadGuard.check(new ByteArrayInputStream(data)))
                .isInstanceOf(YuzplusException.class)
                .hasMessage("import.tooLarge");
    }

    @Test
    void ochilganHajmiChegaradanKichikFaylOtadi() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("xl/worksheets/sheet1.xml"));
            byte[] chunk = new byte[1024 * 1024];
            for (int i = 0; i < 24; i++) {
                zip.write(chunk);
            }
            zip.closeEntry();
        }
        byte[] data = bytes.toByteArray();
        assertThat(ExcelUploadGuard.check(new ByteArrayInputStream(data)).readAllBytes()).isEqualTo(data);
    }

    @Test
    void oqibBolmaydiganZipRadEtiladi() throws IOException {
        byte[] xlsx;
        try (XSSFWorkbook wb = new XSSFWorkbook();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            wb.createSheet("A").createRow(0).createCell(0).setCellValue("Analgin");
            wb.write(out);
            xlsx = out.toByteArray();
        }
        // birinchi yozuvning siqish usuli (LOC sarlavhasi, 8-bayt) nomaʼlum qiymatga
        xlsx[8] = 99;
        xlsx[9] = 0;
        byte[] data = xlsx;
        assertThatThrownBy(() -> ExcelUploadGuard.check(new ByteArrayInputStream(data))).isInstanceOf(IOException.class);
    }

    @Test
    void poiChegaralariOrnatilgan() {
        ExcelUploadGuard.applyPoiLimits();
        assertThat(ZipSecureFile.getMaxEntrySize()).isEqualTo(ExcelUploadGuard.MAX_UNPACKED_BYTES);
        assertThat(ZipSecureFile.getMinInflateRatio()).isEqualTo(ExcelUploadGuard.MIN_INFLATE_RATIO);
    }

    @Test
    void birVaqtdaIkkitaImportUchinchisi429() throws Exception {
        CountDownLatch held = new CountDownLatch(2);
        CountDownLatch done = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 2; i++) {
                pool.submit(() -> {
                    try (ExcelUploadGuard.Permit _ = ExcelUploadGuard.permit()) {
                        held.countDown();
                        done.await();
                    }
                    return null;
                });
            }
            assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(ExcelUploadGuard::permit)
                    .isInstanceOfSatisfying(YuzplusException.class, e -> {
                        assertThat(e.code()).isEqualTo("import.busy");
                        assertThat(e.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    });
        } finally {
            done.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
        // boʻshagach — yana olinadi; bitta oqim ichida ichma-ich olish oʻzini bloklamaydi
        try (ExcelUploadGuard.Permit a = ExcelUploadGuard.permit();
                ExcelUploadGuard.Permit b = ExcelUploadGuard.permit();
                ExcelUploadGuard.Permit c = ExcelUploadGuard.permit()) {
            assertThat(List.of(a, b, c)).hasSize(3);
        }
    }
}
