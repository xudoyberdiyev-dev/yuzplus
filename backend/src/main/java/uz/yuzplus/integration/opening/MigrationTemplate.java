package uz.yuzplus.integration.opening;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import uz.yuzplus.integration.opening.OpeningImportTemplate.SheetSpec;

/**
 * KOʻCH-4: koʻchish ustasining 100+ shabloni — bitta fayl, 7 varaq: mahsulotlar, mijozlar, taʼminotchilar (sarlavha nomlari mavjud
 * import ustalari bilan bir xil; namuna qatorsiz — namuna tasodifan karta boʻlib yaratilmasin) va boshlangʻich qoldiqning 4 varagʻi
 * ({@link OpeningImportTemplate#SHEETS}). Mijoz limiti va toʻlov muddati ustada yozilmaydi (filial sharti) — shablonda yoʻq.
 */
final class MigrationTemplate {

    private MigrationTemplate() {}

    static final List<SheetSpec> CATALOG = List.of(
            new SheetSpec("Mahsulotlar",
                    List.of("Kod", "Nomi", "Klassifikator nomi", "Ishlab chiqaruvchi", "Kategoriya", "Shtrix-kod", "IKPU", "Farm ID", "QQS"),
                    List.of(), List.of()),
            new SheetSpec("Mijozlar", List.of("STIR", "Nomi", "Turi", "Hudud", "Manzil", "Telefon"), List.of(), List.of()),
            new SheetSpec("Taʼminotchilar", List.of("STIR", "Nomi", "Hudud", "Manzil", "Telefon"), List.of(), List.of()));

    static void write(OutputStream out) throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            OpeningImportTemplate.sheets(wb, CATALOG);
            OpeningImportTemplate.sheets(wb, OpeningImportTemplate.SHEETS);
            wb.write(out);
        }
    }
}
