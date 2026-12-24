package uz.yuzplus.sales.order;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import uz.yuzplus.shared.gs1.MarkCodeFile;

/**
 * Markirovka kodlari fayli (egasi 13.11, O5): oʻqish — {@link MarkCodeFile} (MK1 dan umumiy, kirimdagi kodlar reyestri ham
 * ishlatadi); bu yerda — buyurtma markirovkasi uchun nom va namuna fayl.
 */
final class MarkingImport {

    static final int MAX_CODES = MarkCodeFile.MAX_CODES;

    /** Fayldagi bitta kod: Excel/CSV qator raqami (1 dan) va matni. */
    record FileCode(int row, String code, String gtin) {

        FileCode(int row, String code) {
            this(row, code, null);
        }
    }

    private MarkingImport() {}

    static List<FileCode> read(String fileName, InputStream in) {
        return map(MarkCodeFile.read(fileName, in));
    }

    private static List<FileCode> map(List<MarkCodeFile.FileCode> in) {
        return in.stream().map(c -> new FileCode(c.row(), c.code(), c.gtin())).toList();
    }

    /** Namuna fayl (O16, egasi formati): «Markirovka kodi» | «GTIN»; mahsulot sarlavhasi, ostida quti (SSCC) va dona kodlari. */
    static void template(OutputStream out) throws IOException {
        MarkCodesSheet.write(out, "Kodlar", List.of(
                new MarkCodesSheet.Entry("Namuna dori 500 mg №10", "4780011675089", "00047800116744728760", true),
                new MarkCodesSheet.Entry("Namuna dori 500 mg №10", "4780011675089", "00047800116744727275", true),
                new MarkCodesSheet.Entry("Namuna dori 500 mg №10", "4780011675089", "0104780011675089217HTFlJLN7jbo3", false)));
    }
}
