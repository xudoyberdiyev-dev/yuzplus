package uz.yuzplus.shared.excel;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import uz.yuzplus.shared.error.YuzplusException;

/**
 * Yuklangan CSV/TXT faylni chegaralar bilan oʻqish — .xlsx uchun {@link ExcelUploadGuard} dagi himoyaning CSV dagi mosi. Chegaralar
 * oʻqish paytida tekshiriladi (fayl avval toʻliq xotiraga olinmaydi): fayl hajmi va kataklar soni oshsa — {@code import.tooLarge},
 * qator yoki katak uzunligi oshsa — {@code import.textTooLong}. Bir vaqtda ochiladigan fayllar soni — Excel bilan umumiy ({@link ExcelUploadGuard#permit()}).
 */
public final class CsvReader {

    /** Matn fayli hajmi chegarasi — import oynalaridagi «10 MB gacha» bilan bir xil (20 000 qatorli kirillcha fayl ≈ 8,3 MB). */
    public static final int MAX_BYTES = 10 * 1024 * 1024;

    /** Bitta fizik qator uzunligi (belgi). */
    static final int MAX_LINE_CHARS = 64 * 1024;

    /** Bitta katak uzunligi — Excel’dagi chegara bilan bir xil. */
    static final int MAX_CELL_CHARS = 32_767;

    /** Fayldagi kataklar soni (qator oxiridagi boʻsh kataklar hisobga kirmaydi). */
    static final int MAX_CELLS = 1_000_000;

    private static final char BOM = '\uFEFF';

    private CsvReader() {}

    /** Koʻpi bilan {@code maxLines} ta qator (UTF-8, BOM olib tashlanadi); qolgani oʻqilmaydi. */
    public static List<String> lines(InputStream in, int maxLines) throws IOException {
        List<String> out = new ArrayList<>();
        try (ExcelUploadGuard.Permit _ = ExcelUploadGuard.permit();
                Reader r = new BufferedReader(new InputStreamReader(new Limited(new BufferedInputStream(in)), StandardCharsets.UTF_8))) {
            StringBuilder line = new StringBuilder();
            boolean afterCr = false;
            boolean open = false; // qatorda belgi bor yoki yangi qator boshlangan
            int c;
            while (out.size() < maxLines && (c = r.read()) >= 0) {
                if (c == '\n' && afterCr) {
                    afterCr = false;
                    continue;
                }
                afterCr = c == '\r';
                if (c == '\n' || c == '\r') {
                    out.add(line.toString());
                    line.setLength(0);
                    open = false;
                    continue;
                }
                open = true;
                if (c == BOM && out.isEmpty() && line.isEmpty()) {
                    continue;
                }
                if (line.length() >= MAX_LINE_CHARS) {
                    throw textTooLong();
                }
                line.append((char) c);
            }
            if (open && out.size() < maxLines) {
                out.add(line.toString());
            }
        }
        return out;
    }

    /**
     * Qatorlar va kataklar: ajratkich — «;», «,» yoki tab (birinchi qatordan aniqlanadi), qoʻshtirnoqlar, {@link ExcelText#unquote}.
     * {@code maxCols} dan keyingi ustunlar tashlab yuboriladi. Boʻsh fayl — {@code import.empty}, oʻqib boʻlmasa —
     * {@code import.unreadableAny}.
     */
    public static List<List<String>> rows(InputStream in, int maxLines, int maxCols) {
        try (ExcelUploadGuard.Permit _ = ExcelUploadGuard.permit()) {
            List<String> lines = lines(in, maxLines);
            if (lines.isEmpty()) {
                throw YuzplusException.badRequest("import.empty");
            }
            return parse(lines, separator(lines.getFirst()), maxCols);
        } catch (IOException e) {
            throw YuzplusException.badRequest("import.unreadableAny");
        }
    }

    private static char separator(String first) {
        long semi = first.chars().filter(c -> c == ';').count();
        long comma = first.chars().filter(c -> c == ',').count();
        long tab = first.chars().filter(c -> c == '\t').count();
        if (tab > semi && tab > comma) {
            return '\t';
        }
        return comma > semi ? ',' : ';';
    }

    private static List<List<String>> parse(List<String> lines, char sep, int maxCols) {
        List<List<String>> rows = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        List<String> row = new ArrayList<>();
        boolean quoted = false;
        long cells = 0;
        for (String line : lines) {
            for (int i = 0; i < line.length(); i++) {
                char ch = line.charAt(i);
                if (quoted) {
                    if (ch == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        append(cell, '"');
                        i++;
                    } else if (ch == '"') {
                        quoted = false;
                    } else {
                        append(cell, ch);
                    }
                } else if (ch == '"' && cell.isEmpty()) {
                    quoted = true;
                } else if (ch == sep) {
                    add(row, cell, maxCols);
                } else {
                    append(cell, ch);
                }
            }
            if (quoted) {
                append(cell, '\n');
                continue;
            }
            add(row, cell, maxCols);
            while (!row.isEmpty() && row.getLast().isEmpty()) {
                row.removeLast();
            }
            cells += row.size();
            if (cells > MAX_CELLS) {
                throw tooLarge();
            }
            rows.add(row);
            row = new ArrayList<>();
        }
        while (!rows.isEmpty() && rows.getLast().isEmpty()) {
            rows.removeLast();
        }
        return rows;
    }

    private static void append(StringBuilder cell, char c) {
        if (cell.length() >= MAX_CELL_CHARS) {
            throw textTooLong();
        }
        cell.append(c);
    }

    private static void add(List<String> row, StringBuilder cell, int maxCols) {
        if (row.size() < maxCols) {
            row.add(cell.isEmpty() ? "" : ExcelText.unquote(cell.toString().strip()).strip());
        }
        cell.setLength(0);
    }

    private static YuzplusException tooLarge() {
        return YuzplusException.badRequest("import.tooLarge", MAX_BYTES / (1024 * 1024));
    }

    /** Koʻpincha sabab — yopilmagan qoʻshtirnoq: keyingi qatorlar bitta katakka yigʻiladi. */
    private static YuzplusException textTooLong() {
        return YuzplusException.badRequest("import.textTooLong");
    }

    /** Oʻqilgan baytlarni sanaydi: {@link #MAX_BYTES} dan oshsa — oʻqish toʻxtaydi. */
    private static final class Limited extends FilterInputStream {
        private long total;

        Limited(InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) {
                count(1);
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) {
                count(n);
            }
            return n;
        }

        private void count(int n) {
            total += n;
            if (total > MAX_BYTES) {
                throw tooLarge();
            }
        }
    }
}
