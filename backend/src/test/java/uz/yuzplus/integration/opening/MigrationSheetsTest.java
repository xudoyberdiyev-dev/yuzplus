package uz.yuzplus.integration.opening;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import uz.yuzplus.integration.opening.MigrationSheets.SheetGuess;
import uz.yuzplus.integration.opening.MigrationSheets.SheetKind;

/** KOʻCH-2: varaq turini aniqlash — SmartUp, 1C, 100+ shabloni, aralash fayl, nomaʼlum varaq. */
class MigrationSheetsTest {

    private static void sheet(XSSFWorkbook wb, String name, List<List<String>> rows) {
        Sheet s = wb.createSheet(name);
        for (int i = 0; i < rows.size(); i++) {
            Row r = s.createRow(i);
            for (int c = 0; c < rows.get(i).size(); c++) {
                if (!rows.get(i).get(c).isEmpty()) {
                    r.createCell(c).setCellValue(rows.get(i).get(c));
                }
            }
        }
    }

    private static SheetGuess only(List<List<String>> rows, String name) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            sheet(wb, name, rows);
            List<SheetGuess> g = MigrationSheets.classify(wb);
            assertThat(g).hasSize(1);
            return g.getFirst();
        }
    }

    @Test
    void templateFileWithSevenSheetsIsRecognised() throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            sheet(wb, "Mahsulotlar", List.of(
                    List.of("Mahsulot kodi", "Mahsulot nomi", "Shtrix kod", "Ishlab chiqaruvchi", "MXIK", "Toifa"),
                    List.of("1001", "Paratsetamol 500 mg", "4780000000017", "Nika Pharm", "03004001001000000", "Dorilar")));
            sheet(wb, "Mijozlar", List.of(
                    List.of("STIR", "Mijoz nomi", "Manzil", "Telefon"),
                    List.of("301234567", "Shifo dorixonasi", "Toshkent", "+998901234567")));
            sheet(wb, "Taʼminotchilar", List.of(
                    List.of("STIR", "Yetkazib beruvchi", "Manzil", "Telefon"),
                    List.of("302345678", "Farm Ulgurji", "Toshkent", "+998711234567")));
            sheet(wb, "Tovar", List.of(
                    List.of("Filial", "Ombor", "Mahsulot kodi", "Mahsulot nomi", "Partiya", "Yaroqlilik", "Tannarx", "Soni"),
                    List.of("TSH", "Asosiy", "1001", "", "P-1", "30.09.2028", "1200", "10"),
                    List.of("TSH", "Asosiy", "1002", "", "P-2", "30.09.2028", "1500", "5")));
            sheet(wb, "Mijozlar qarzi", List.of(List.of("Filial", "STIR", "Mijoz", "Summa"), List.of("TSH", "301234567", "", "150000")));
            sheet(wb, "YB qarzi", List.of(List.of("Filial", "STIR", "Yetkazib beruvchi", "Summa"), List.of("TSH", "302345678", "", "50000")));
            sheet(wb, "Kassa va bank", List.of(List.of("Filial", "Hisob", "Summa"), List.of("TSH", "Asosiy kassa", "1000000")));

            List<SheetGuess> g = MigrationSheets.classify(wb);
            assertThat(g).extracting(SheetGuess::kind).containsExactly(SheetKind.PRODUCTS, SheetKind.CUSTOMERS, SheetKind.SUPPLIERS,
                    SheetKind.GOODS, SheetKind.CUSTOMER_DEBT, SheetKind.SUPPLIER_DEBT, SheetKind.MONEY);
            assertThat(g).allMatch(SheetGuess::confident);
            assertThat(g).extracting(SheetGuess::headerRow).containsOnly(1);
            assertThat(g.get(3).rows()).isEqualTo(2);
            assertThat(g.get(0).rows()).isEqualTo(1);
        }
    }

    @Test
    void smartUpStockReportWithTitleRowsAbove() throws Exception {
        SheetGuess g = only(List.of(
                List.of("Остатки товаров на 18.12.2026"),
                List.of(""),
                List.of("Склад", "Код", "Наименование", "Серия", "Срок годности", "Себестоимость", "Количество"),
                List.of("Асосий", "1001", "Парацетамол", "P-1", "30.09.2028", "1200", "10")), "Лист1");
        assertThat(g.kind()).isEqualTo(SheetKind.GOODS);
        assertThat(g.headerRow()).isEqualTo(3);
        assertThat(g.rows()).isEqualTo(1);
    }

    @Test
    void oneCProductAndCounterpartyListsInRussian() throws Exception {
        SheetGuess products = only(List.of(
                List.of("Код", "Наименование", "Штрихкод", "Производитель", "НДС"),
                List.of("00-001", "Аспирин", "4600000000001", "Bayer", "12%")), "Номенклатура");
        assertThat(products.kind()).isEqualTo(SheetKind.PRODUCTS);

        SheetGuess suppliers = only(List.of(
                List.of("Наименование", "ИНН", "Адрес", "Телефон"),
                List.of("ООО Фарм", "302345678", "Ташкент", "71 123 45 67")), "Поставщики");
        assertThat(suppliers.kind()).isEqualTo(SheetKind.SUPPLIERS);
        assertThat(suppliers.confident()).isTrue();

        SheetGuess customers = only(List.of(
                List.of("Контрагент", "ИНН", "Адрес"),
                List.of("Аптека 1", "301234567", "Ташкент")), "Клиенты");
        assertThat(customers.kind()).isEqualTo(SheetKind.CUSTOMERS);
    }

    @Test
    void counterpartyListWithoutSideIsCustomersButNotConfident() throws Exception {
        SheetGuess g = only(List.of(List.of("STIR", "Kontragent", "Manzil", "Telefon"), List.of("301234567", "A", "B", "C")), "Varaq1");
        assertThat(g.kind()).isEqualTo(SheetKind.CUSTOMERS);
        assertThat(g.confident()).isFalse();
    }

    @Test
    void oneCSaldoSheetForAccount60IsSupplierDebt() throws Exception {
        SheetGuess g = only(List.of(
                List.of("Оборотно-сальдовая ведомость по счету 60"),
                List.of("Контрагент", "ИНН", "Сальдо на конец периода"),
                List.of("ООО Фарм", "302345678", "500000")), "Кредиторы");
        assertThat(g.kind()).isEqualTo(SheetKind.SUPPLIER_DEBT);
        assertThat(g.headerRow()).isEqualTo(2);
    }

    @Test
    void unknownAndAmbiguousSheets() throws Exception {
        SheetGuess notes = only(List.of(List.of("Izoh"), List.of("Bu varaqda faqat matn")), "Izoh");
        assertThat(notes.kind()).isEqualTo(SheetKind.UNKNOWN);
        assertThat(notes.headerRow()).isZero();

        // Summa bor, lekin mijozmi yoki taʼminotchimi — aniqlanmaydi
        SheetGuess debt = only(List.of(List.of("STIR", "Kontragent", "Summa"), List.of("301234567", "A", "100")), "Varaq1");
        assertThat(debt.kind()).isEqualTo(SheetKind.UNKNOWN);
        assertThat(debt.confident()).isFalse();
        assertThat(debt.headerRow()).isEqualTo(1);
    }

    @Test
    void ownTemplateWithSevenSheetsIsRecognised() throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        MigrationTemplate.write(out);
        try (XSSFWorkbook wb = new XSSFWorkbook(new java.io.ByteArrayInputStream(out.toByteArray()))) {
            List<SheetGuess> g = MigrationSheets.classify(wb);
            assertThat(g).extracting(SheetGuess::kind).containsExactly(SheetKind.PRODUCTS, SheetKind.CUSTOMERS, SheetKind.SUPPLIERS,
                    SheetKind.GOODS, SheetKind.CUSTOMER_DEBT, SheetKind.SUPPLIER_DEBT, SheetKind.MONEY);
            assertThat(g).allMatch(SheetGuess::confident);
            // Katalog varaqlarida namuna yoʻq — tasodifan karta yaratilmaydi
            assertThat(g.subList(0, 3)).extracting(SheetGuess::rows).containsOnly(0);
        }
    }

    @Test
    void stemsMatchWordStartsOnly() {
        assertThat(MigrationSheets.hit("telefon raqami", "tel")).isTrue();
        assertThat(MigrationSheets.hit("производитель", "тел")).isFalse();
        assertThat(MigrationSheets.hit("лекарственная форма", "лекарственная форма")).isTrue();
        assertThat(MigrationSheets.hit("ставка ндс", "ндс")).isTrue();
    }
}
