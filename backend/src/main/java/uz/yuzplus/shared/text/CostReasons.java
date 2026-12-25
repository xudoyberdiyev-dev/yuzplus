package uz.yuzplus.shared.text;

import java.util.ArrayList;
import java.util.List;

/**
 * TK-9: tasdiq sabablaridagi tannarx qatori belgilanadi (koʻrinmas belgi bilan saqlanadi). {@code prices.cost} ruxsatisiz
 * xodimga qator raqami/mahsulotsiz umumiy matn qaytadi.
 */
public final class CostReasons {

    /** Saqlangan matndagi tannarx sababi belgisi (U+2063). */
    public static final String MARK = "\u2063";

    private CostReasons() {}

    public static String mark(String reason) {
        return MARK + reason;
    }

    /** Koʻrsatish: belgi olib tashlanadi; {@code costVisible=false} — belgilangan qatorlar bitta umumiy matnga almashadi. */
    public static List<String> display(List<String> stored, boolean costVisible, Texts texts) {
        List<String> out = new ArrayList<>();
        boolean generic = false;
        for (String r : stored) {
            if (!r.startsWith(MARK)) {
                out.add(r);
            } else if (costVisible) {
                out.add(r.substring(MARK.length()));
            } else if (!generic) {
                out.add(texts.get("issue.order.belowCostHidden"));
                generic = true;
            }
        }
        return out;
    }
}
