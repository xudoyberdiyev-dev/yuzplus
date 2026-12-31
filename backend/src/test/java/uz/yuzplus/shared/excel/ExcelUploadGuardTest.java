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
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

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
                Tenant company = company(10 + i); // har kompaniyaga bittadan — ikkalasi birga global chegarani toʻldiradi
                pool.submit(() -> {
                    try (TenantContext.Scope _ = TenantContext.enter(company);
                            ExcelUploadGuard.Permit _ = ExcelUploadGuard.permit()) {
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

    static Tenant company(long id) {
        return new Tenant(id, Tenant.schemaFor(id));
    }

    /** Bitta kompaniya ikkala global oʻrinni egallay olmaydi: A ning ikkinchi soʻrovi — 429, B esa boʻsh oʻrinni oladi. */
    @Test
    void bittaKompaniyaBittaOrin_boshqaKompaniyaBoshOrinniOladi() throws Exception {
        Tenant a = company(21);
        Tenant b = company(22);
        CountDownLatch aHeld = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            pool.submit(() -> {
                try (TenantContext.Scope _ = TenantContext.enter(a);
                        ExcelUploadGuard.Permit _ = ExcelUploadGuard.permit()) {
                    aHeld.countDown();
                    done.await();
                }
                return null;
            });
            assertThat(aHeld.await(10, TimeUnit.SECONDS)).isTrue();
            // A ning ikkinchi oqimi — global oʻrin boʻsh boʻlsa ham rad
            var aSecond = pool.submit(() -> {
                try (TenantContext.Scope _ = TenantContext.enter(a);
                        ExcelUploadGuard.Permit _ = ExcelUploadGuard.permit()) {
                    return "olindi";
                } catch (YuzplusException e) {
                    return e.status() + " " + e.code();
                }
            });
            assertThat(aSecond.get(10, TimeUnit.SECONDS)).isEqualTo(HttpStatus.TOO_MANY_REQUESTS + " import.busy");
            // B kompaniya — boʻsh global oʻrinni oladi
            CountDownLatch bHeld = new CountDownLatch(1);
            pool.submit(() -> {
                try (TenantContext.Scope _ = TenantContext.enter(b);
                        ExcelUploadGuard.Permit _ = ExcelUploadGuard.permit()) {
                    bHeld.countDown();
                    done.await();
                }
                return null;
            });
            assertThat(bHeld.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(ExcelUploadGuard.inUse()).isEqualTo(ExcelUploadGuard.MAX_PARALLEL);
            // global chegara saqlanadi: uchinchi kompaniya ham kutib — 429
            try (TenantContext.Scope _ = TenantContext.enter(company(23))) {
                assertThatThrownBy(ExcelUploadGuard::permit)
                        .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("import.busy"));
            }
        } finally {
            done.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
        // hammasi boʻshatildi, kompaniya kalitlari xaritada qolmadi
        assertThat(ExcelUploadGuard.inUse()).isZero();
        assertThat(ExcelUploadGuard.busyCompanies()).isZero();
        try (TenantContext.Scope _ = TenantContext.enter(a);
                ExcelUploadGuard.Permit _ = ExcelUploadGuard.permit()) {
            assertThat(ExcelUploadGuard.busyCompanies()).isEqualTo(1);
        }
        assertThat(ExcelUploadGuard.busyCompanies()).isZero();
    }

    /** Kompaniya oʻrni kutish vaqtida boʻshasa — xuddi shu kompaniyaning keyingi soʻrovi kutib oladi. */
    @Test
    void kompaniyaOrniKutishDavomidaBoshasaOlinadi() throws Exception {
        Tenant a = company(31);
        CountDownLatch aHeld = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            pool.submit(() -> {
                try (TenantContext.Scope _ = TenantContext.enter(a);
                        ExcelUploadGuard.Permit _ = ExcelUploadGuard.permit()) {
                    aHeld.countDown();
                    Thread.sleep(300);
                }
                return null;
            });
            assertThat(aHeld.await(10, TimeUnit.SECONDS)).isTrue();
            try (TenantContext.Scope _ = TenantContext.enter(a);
                    ExcelUploadGuard.Permit p = ExcelUploadGuard.permit()) {
                assertThat(p).isNotNull();
            }
        } finally {
            pool.shutdown();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(ExcelUploadGuard.busyCompanies()).isZero();
    }

    /** Ruxsat boshqa oqimda yopilsa — istisno, lekin oʻrin oqmaydi; asl oqimning keyingi permit() i haqiqiy oʻrin oladi. */
    @Test
    void boshqaOqimdaYopish_istisno_orinBoshatiladi() throws Exception {
        Tenant a = company(41);
        ExecutorService other = Executors.newSingleThreadExecutor();
        try (TenantContext.Scope _ = TenantContext.enter(a)) {
            ExcelUploadGuard.Permit outer = ExcelUploadGuard.permit();
            ExcelUploadGuard.Permit inner = ExcelUploadGuard.permit();
            assertThat(ExcelUploadGuard.inUse()).isEqualTo(1);
            var result = other.submit(() -> {
                try {
                    outer.close();
                    return "yopildi";
                } catch (IllegalStateException e) {
                    return "istisno";
                }
            });
            assertThat(result.get(10, TimeUnit.SECONDS)).isEqualTo("istisno");
            assertThat(ExcelUploadGuard.inUse()).isZero();
            assertThat(ExcelUploadGuard.busyCompanies()).isZero();

            // asl oqim: eski HELD qolgan boʻlsa ham — yangi, haqiqiy oʻrin olinadi
            try (ExcelUploadGuard.Permit fresh = ExcelUploadGuard.permit()) {
                assertThat(fresh).isNotNull();
                assertThat(ExcelUploadGuard.inUse()).isEqualTo(1);
                assertThat(ExcelUploadGuard.busyCompanies()).isEqualTo(1);
                // eski ichki ruxsatni yopish yangi oʻrinni boʻshatmaydi
                inner.close();
                assertThat(ExcelUploadGuard.inUse()).isEqualTo(1);
            }
            assertThat(ExcelUploadGuard.inUse()).isZero();
            assertThat(ExcelUploadGuard.busyCompanies()).isZero();
            // takroriy yopish — hech narsa qilmaydi
            outer.close();
            assertThat(ExcelUploadGuard.inUse()).isZero();
        } finally {
            other.shutdown();
            assertThat(other.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
        // ThreadLocal ham tozalangan: keyingi permit() yana oʻrin oladi va qaytaradi
        try (ExcelUploadGuard.Permit _ = ExcelUploadGuard.permit()) {
            assertThat(ExcelUploadGuard.inUse()).isEqualTo(1);
        }
        assertThat(ExcelUploadGuard.inUse()).isZero();
    }

    private static byte[] ole2With(String... entries) throws IOException {
        try (POIFSFileSystem fs = new POIFSFileSystem();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (String name : entries) {
                fs.createDocument(new ByteArrayInputStream(new byte[] {1, 2, 3, 4}), name);
            }
            fs.writeFilesystem(out);
            return out.toByteArray();
        }
    }

    @Test
    void ole2IchidagiPaketRadEtiladi() throws IOException {
        for (String[] entries : List.of(
                new String[] {"EncryptionInfo", "EncryptedPackage"},
                new String[] {"EncryptionInfo"},
                new String[] {"encryptedpackage"},
                new String[] {"Package"})) {
            byte[] data = ole2With(entries);
            assertThatThrownBy(() -> ExcelUploadGuard.check(new ByteArrayInputStream(data)))
                    .isInstanceOfSatisfying(YuzplusException.class, e -> {
                        assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(e.code()).isEqualTo("import.unreadable");
                    });
        }
    }

    @Test
    void eskiXlsOtadiVaPoiOqiydi() throws IOException {
        byte[] xls;
        try (HSSFWorkbook wb = new HSSFWorkbook();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            wb.createSheet("A").createRow(0).createCell(0).setCellValue("Analgin");
            wb.write(out);
            xls = out.toByteArray();
        }
        try (Workbook wb = WorkbookFactory.create(ExcelUploadGuard.check(new ByteArrayInputStream(xls)))) {
            assertThat(wb.getSheetAt(0).getRow(0).getCell(0).getStringCellValue()).isEqualTo("Analgin");
        }
    }
}
