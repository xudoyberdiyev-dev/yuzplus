# Flyway migratsiyalari

- `db/migration/` — har kompaniya sxemasi (`V<N>__<nom>.sql`), `db/platform/` — platforma sxemasi (`P<N>__<nom>.sql`).
- Mavjud migratsiya **hech qachon** oʻzgartirilmaydi. `outOfOrder=false`: yangi raqam doim eng kattasidan keyin.
- Bu fayl Flyway tomonidan oʻqilmaydi (faqat `.sql`).

## Boʻsh (band, ishlatilmaydi) raqamlar

Quyidagi raqamlar parallel branch’larda band qilingan, lekin develop’ga kelmagan (boshqa raqamga koʻchirilgan yoki bekor
qilingan). Flyway `outOfOrder=false` boʻlgani uchun ular **endi ishlatilmaydi** — kattaroq raqamli migratsiyalar
qoʻllangan bazalarda bunday fayl qoʻshilsa, Flyway uni qoʻllamaydi (yoki tekshiruvda yiqiladi).

| Raqam | Holat |
|---|---|
| V152 | boʻsh — ishlatilmaydi |
| V189 | band edi (kirish himoyasi), V191 ga koʻchirilgan — ishlatilmaydi |
| V193 | band edi, develop’ga kelmagan — ishlatilmaydi |
| V194 | band edi, develop’ga kelmagan — ishlatilmaydi |
| V208 | band edi (xato jurnali — kirishsiz belgi), V210 ga koʻchirilgan — ishlatilmaydi |

Platforma (`P`) raqamlari ketma-ket (P1–P27); keyingi raqamlar boshqaruvchi beradi.
