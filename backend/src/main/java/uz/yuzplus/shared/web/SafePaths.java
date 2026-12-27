package uz.yuzplus.shared.web;

/**
 * Logga va xato jurnaliga yoziladigan soʻrov yoʻli: bir martalik havola qiymati (taklif / parol tiklash) yashiriladi,
 * qolgan yoʻllar oʻzgarmaydi.
 */
public final class SafePaths {

    private static final String[] SECRET_SEGMENTS = {"/invite/", "/password/reset/"};

    private SafePaths() {}

    public static String safeUri(String uri) {
        if (uri == null) {
            return null;
        }
        for (String seg : SECRET_SEGMENTS) {
            int i = uri.indexOf(seg);
            if (i >= 0 && uri.length() > i + seg.length()) {
                return uri.substring(0, i + seg.length()) + "…";
            }
        }
        return uri;
    }
}
