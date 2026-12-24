package uz.yuzplus.shared.excel;

import org.springframework.stereotype.Component;

/** Ilova ishga tushganda POI zip chegaralarini oʻrnatadi ({@link ExcelUploadGuard#applyPoiLimits()}). */
@Component
class PoiLimits {

    PoiLimits() {
        ExcelUploadGuard.applyPoiLimits();
    }
}
