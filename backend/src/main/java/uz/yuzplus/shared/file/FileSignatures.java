package uz.yuzplus.shared.file;

import java.util.Optional;

/** Yuklangan fayl turi — mazmunining boshidagi baytlar boʻyicha (mijoz yuborgan Content-Type ga ishonilmaydi). */
public final class FileSignatures {

    public static final String JPEG = "image/jpeg";
    public static final String PNG = "image/png";
    public static final String WEBP = "image/webp";
    public static final String PDF = "application/pdf";

    private FileSignatures() {}

    /** Mazmun koʻrsatilgan turga mos: PDF «%PDF», JPEG FF D8 FF, PNG 89 «PNG», WEBP «RIFF….WEBP». */
    public static boolean matches(String type, byte[] d) {
        if (type == null || d == null) {
            return false;
        }
        return switch (type) {
            case PDF -> d.length >= 4 && d[0] == '%' && d[1] == 'P' && d[2] == 'D' && d[3] == 'F';
            case JPEG -> d.length >= 3 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8 && (d[2] & 0xFF) == 0xFF;
            case PNG -> d.length >= 4 && (d[0] & 0xFF) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G';
            case WEBP -> d.length >= 12 && d[0] == 'R' && d[1] == 'I' && d[2] == 'F' && d[3] == 'F'
                    && d[8] == 'W' && d[9] == 'E' && d[10] == 'B' && d[11] == 'P';
            default -> false;
        };
    }

    /** Rasm turi (JPEG/PNG/WEBP) mazmun boʻyicha; boshqa narsa — boʻsh. */
    public static Optional<String> image(byte[] d) {
        for (String t : new String[] {JPEG, PNG, WEBP}) {
            if (matches(t, d)) {
                return Optional.of(t);
            }
        }
        return Optional.empty();
    }
}
