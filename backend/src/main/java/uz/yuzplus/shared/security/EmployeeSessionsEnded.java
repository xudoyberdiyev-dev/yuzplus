package uz.yuzplus.shared.security;

/**
 * Xodimning shu kompaniyadagi veb-seanslari tugatildi (bloklash, filial/rol doirasi oʻzgarishi, «Seanslarni tugatish», parolni
 * tiklash). Tranzaksiya ichida eʼlon qilinadi; tinglovchilar (masalan, bildirishnomalar oqimi) yakunlangach ochiq ulanishlarni
 * yopadi — qayta ulanish yangi seans va yangi doira bilan boʻladi.
 */
public record EmployeeSessionsEnded(long companyId, long employeeId) {}
