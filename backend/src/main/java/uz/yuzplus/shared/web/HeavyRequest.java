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
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface HeavyRequest {
}
