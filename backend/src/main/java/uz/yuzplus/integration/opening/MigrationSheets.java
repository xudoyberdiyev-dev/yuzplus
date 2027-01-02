package uz.yuzplus.integration.opening;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import uz.yuzplus.integration.opening.OpeningImportModels.Section;
import uz.yuzplus.integration.opening.OpeningImportSheets.Field;
import uz.yuzplus.integration.opening.OpeningImportSheets.Header;

/**
 * KOʻCH-2: koʻchish faylining har varagʻi nima ekanini aniqlash (reja 2.2 {@code MigrationSheets}). Qoldiq, qarz va kassa
 * varaqlari — BQ1 qoidasi bilan ({@link OpeningImportSheets#findHeader}, {@link OpeningImportSheets#section}); boʻlmasa —
 * mahsulot kartochkalari (MXIK, ishlab chiqaruvchi, toifa…) yoki mijoz / taʼminotchi roʻyxati (STIR, manzil, telefon…).
 * Frontenddagi {@code features/migration/sheet-kind.ts} bilan bir xil gʻoya; yakuniy tekshiruv — mavjud import qoidalari.
 * Bazaga bogʻliq emas — birlik testlari bilan.
 */
final class MigrationSheets {

    private MigrationSheets() {}

    enum SheetKind { PRODUCTS, CUSTOMERS, SUPPLIERS, GOODS, CUSTOMER_DEBT, SUPPLIER_DEBT, MONEY, UNKNOWN }

    /** Varaq: nomi, turi, sarlavha qatori (1 dan; aniqlanmasa — 0), ishonch va maʼlumot qatorlari soni. */
    record SheetGuess(String name, SheetKind kind, int headerRow, boolean confident, int rows) {}

    /** Bir faylda koʻpi bilan shuncha varaq koʻriladi. */
    static final int MAX_SHEETS = 30;

    /** Kartochka sarlavhasi shu qatorlar ichida qidiriladi. */
    private static final int CARD_HEADER_ROWS = 12;

    /** Mahsulot kartochkasiga xos ustunlar (qoldiq hisobotida boʻlmaydi). Bir soʻz — soʻz boshi; bir necha soʻz — ibora. */
    private static final List<String> PRODUCT_STRONG = List.of("mxik", "мхик", "ikpu", "икпу", "ishlab chiqaruvchi", "ишлаб чиқарувчи",
            "производитель", "изготовитель", "toifa", "тоифа", "категория", "kategoriya", "klassifikator", "классификатор", "мнн", "mnn",
            "xalqaro nomi", "dori shakli", "дори шакли", "лекарственная форма", "форма выпуска", "qqs", "ққс", "ндс", "nds", "farm id",
            "farmid", "dozasi", "дозировка", "qadoqdagi soni", "в упаковке");

    /** Kontragent kartochkasiga xos ustunlar. */
    private static final List<String> CONTACT = List.of("manzil", "манзил", "адрес", "yuridik manzil", "telefon", "телефон", "tel", "тел",
            "limit", "лимит", "hudud", "ҳудуд", "регион", "viloyat", "вилоят", "область", "tuman", "район", "отсрочка", "email", "почта",
            "mfo", "мфо", "hisob raqami", "расчетный счет", "банк реквизиты", "direktor", "директор", "rahbar", "руководитель");

    private static final List<String> SUPPLIER_EXTRA = List.of("taminotchi", "таъминотчи", "таминотчи", "postavshik");
    private static final List<String> CUSTOMER_EXTRA = List.of("xaridor", "харидор", "pokupatel", "klient");

    static List<SheetGuess> classify(Workbook wb) {
        DataFormatter fmt = new DataFormatter(Locale.ROOT);
        List<SheetGuess> out = new ArrayList<>();
        for (int s = 0; s < wb.getNumberOfSheets() && out.size() < MAX_SHEETS; s++) {
            if (wb.isSheetHidden(s) || wb.isSheetVeryHidden(s)) {
                continue;
            }
            Sheet sheet = wb.getSheetAt(s);
            if (sheet.getPhysicalNumberOfRows() == 0) {
                continue;
            }
            out.add(guess(sheet, fmt));
        }
        return out;
    }

    static SheetGuess guess(Sheet sheet, DataFormatter fmt) {
        String name = sheet.getSheetName();
        Optional<Header> opening = OpeningImportSheets.findHeader(sheet, fmt);
        if (opening.isPresent()) {
            Header h = opening.get();
            Optional<Section> section = OpeningImportSheets.section(name, h);
            if (section.isPresent()) {
                return new SheetGuess(name, kind(section.get()), h.rowIndex() + 1, true, dataRows(sheet, h.dataStart(), fmt));
            }
            // Summa bor, lekin mijozmi yoki taʼminotchimi — aniq emas: foydalanuvchi tanlaydi
            return new SheetGuess(name, SheetKind.UNKNOWN, h.rowIndex() + 1, false, dataRows(sheet, h.dataStart(), fmt));
        }
        int first = Math.max(sheet.getFirstRowNum(), 0);
        Card best = null;
        int bestRow = -1;
        for (int i = first; i <= Math.min(sheet.getLastRowNum(), first + CARD_HEADER_ROWS - 1); i++) {
            Row row = sheet.getRow(i);
            if (row == null) {
                continue;
            }
            Card c = card(titles(row, fmt));
            if (c.score() > 0 && (best == null || c.score() > best.score())) {
                best = c;
                bestRow = i;
            }
        }
        if (best == null || best.score() < 3) {
            return new SheetGuess(name, SheetKind.UNKNOWN, 0, false, 0);
        }
        int rows = dataRows(sheet, bestRow + 1, fmt);
        if (best.kind() == SheetKind.PRODUCTS) {
            return new SheetGuess(name, SheetKind.PRODUCTS, bestRow + 1, true, rows);
        }
        List<String> context = new ArrayList<>();
        context.add(OpeningImportSheets.key(name));
        for (int i = first; i <= bestRow; i++) {
            Row row = sheet.getRow(i);
            if (row != null) {
                context.addAll(titles(row, fmt));
            }
        }
        boolean supplier = context.stream().anyMatch(t -> containsAny(t, OpeningImportSheets.SUPPLIER_HINTS) || containsAny(t, SUPPLIER_EXTRA));
        boolean customer = context.stream().anyMatch(t -> containsAny(t, OpeningImportSheets.CUSTOMER_HINTS) || containsAny(t, CUSTOMER_EXTRA));
        if (supplier == customer) {
            return new SheetGuess(name, SheetKind.CUSTOMERS, bestRow + 1, false, rows);
        }
        return new SheetGuess(name, supplier ? SheetKind.SUPPLIERS : SheetKind.CUSTOMERS, bestRow + 1, true, rows);
    }

    record Card(SheetKind kind, int score) {}

    /** Bitta sarlavha qatori (kalitlar, {@link OpeningImportSheets#key}) — mahsulot yoki kontragent kartochkasi balli. */
    static Card card(List<String> titles) {
        if (titles.size() < 2) {
            return new Card(SheetKind.UNKNOWN, 0);
        }
        boolean qty = false;
        boolean amount = false;
        boolean party = false;
        boolean productId = false;
        for (String t : titles) {
            Optional<Field> f = OpeningImportSheets.field(t);
            if (f.isEmpty()) {
                continue;
            }
            switch (f.get()) {
                case QTY -> qty = true;
                case AMOUNT, DEBIT, CREDIT -> amount = true;
                case PARTY_NAME, PARTY_TIN -> party = true;
                case PRODUCT_NAME, PRODUCT_CODE, BARCODE -> productId = true;
                default -> { }
            }
        }
        long strong = titles.stream().filter(t -> PRODUCT_STRONG.stream().anyMatch(s -> hit(t, s))).count();
        long contact = titles.stream().filter(t -> CONTACT.stream().anyMatch(s -> hit(t, s))).count();
        Card products = !qty && productId && strong > 0 ? new Card(SheetKind.PRODUCTS, (int) (1 + 2 * strong)) : new Card(SheetKind.UNKNOWN, 0);
        Card parties = !qty && !amount && party ? new Card(SheetKind.CUSTOMERS, (int) (2 + contact)) : new Card(SheetKind.UNKNOWN, 0);
        return products.score() >= parties.score() ? products : parties;
    }

    /** Ibora — soʻz chegarasida; bitta soʻz — biror soʻzning boshi («tel» → «telefon», lekin «производитель» emas). */
    static boolean hit(String title, String stem) {
        if (stem.contains(" ")) {
            return (" " + title + " ").contains(" " + stem + " ") || (" " + title).contains(" " + stem);
        }
        return Arrays.stream(title.split(" ")).anyMatch(w -> w.startsWith(stem));
    }

    private static boolean containsAny(String text, List<String> hints) {
        return hints.stream().anyMatch(text::contains);
    }

    private static List<String> titles(Row row, DataFormatter fmt) {
        List<String> out = new ArrayList<>();
        for (Cell c : row) {
            String k = OpeningImportSheets.key(fmt.formatCellValue(c));
            if (!k.isEmpty()) {
                out.add(k);
            }
        }
        return out;
    }

    /**
     * Sarlavhadan keyingi boʻsh boʻlmagan qatorlar soni — {@link Migrations#MAX_ROWS} + 1 dan oshsa sanash toʻxtaydi (chaqiruvchi
     * «> MAX» da rad etadi). Faqat faylda bor qatorlar koʻriladi: A1048576 dagi bitta katak 1 mln qatorli tsiklga aylanmaydi.
     */
    static int dataRows(Sheet sheet, int from, DataFormatter fmt) {
        int n = 0;
        for (Row row : sheet) {
            if (row.getRowNum() < from) {
                continue;
            }
            if (n > Migrations.MAX_ROWS) {
                break;
            }
            if (Stream.iterate(0, c -> c < row.getLastCellNum(), c -> c + 1)
                    .map(row::getCell)
                    .anyMatch(c -> c != null && !fmt.formatCellValue(c).isBlank())) {
                n++;
            }
        }
        return n;
    }

    static SheetKind kind(Section s) {
        return switch (s) {
            case GOODS -> SheetKind.GOODS;
            case CUSTOMER_DEBT -> SheetKind.CUSTOMER_DEBT;
            case SUPPLIER_DEBT -> SheetKind.SUPPLIER_DEBT;
            case MONEY -> SheetKind.MONEY;
        };
    }
}
