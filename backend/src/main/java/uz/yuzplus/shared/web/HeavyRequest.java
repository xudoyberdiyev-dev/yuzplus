package uz.yuzplus.shared.web;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * XV-15: ogʻir soʻrov (Excel/ZIP/PDF eksport va chop etish, Excel/CSV importi, koʻchirish ustasi). Belgilangan controller metodi
 * (yoki butun klass) {@link HeavyRequestLimit} chegarasida: foydalanuvchiga daqiqasiga va bir vaqtda cheklangan soni.
 * <p>Chegara URL boʻyicha emas, aynan shu handler boʻyicha qoʻyiladi. Yangi fayl yasaydigan yoki faylni oʻqiydigan endpoint
 * qoʻshilsa — shu annotatsiya majburiy ({@code HeavyRequestCoverageTest} tekshiradi).
 * <p>{@link #scope()}: bitta hujjat fayli (yoʻlida {@code {id}}: buyurtma/faktura/yuk xati/TTN/kassa PDF, XLSX) — {@link Scope#USER},
 * faqat foydalanuvchi chegarasi, kundalik ishni kompaniya/server bandligi toʻxtatmaydi. Ommaviy eksport, katta hisobot fayli,
 * import, koʻchirish, ZIP — {@link Scope#SHARED}: qoʻshimcha ravishda kompaniya va server boʻyicha umumiy chegara.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface HeavyRequest {

    /** Chegara darajasi (standart — faqat foydalanuvchi). */
    Scope scope() default Scope.USER;

    enum Scope {
        /** Faqat foydalanuvchi boʻyicha (bitta hujjat fayli, shablon). */
        USER,
        /** Foydalanuvchi + kompaniya + server (ommaviy eksport, hisobot fayli, import, koʻchirish, ZIP). */
        SHARED
    }
}
