# SA5 — Qoʻllab-quvvatlash: murojaatlar va SLA (reja va holat, 25.12.2026)

Manba: `PLAN.md` → SA5; dizayn `design/superadmin/Qo'llab-quvvatlash.dc.html` (A–M freymlar), `Qoidalar.dc.html` («Murojaatlar va SLA»,
«Xabarlar jadvali»), `Sozlamalar 12b.dc.html` («Murojaatlar» shablon guruhi), `docs/v2/SA4-reja.md`.

## Qoidalar (dizayndan)
- Holatlar: Yangi · Jarayonda · Mijoz javobi kutilmoqda · Hal qilindi · Yopilgan; «Ochiq» = birinchi uchtasi; son belgilari faqat ochiqlarni sanaydi.
- Birinchi javob muddati: Yuqori — 1 soat, Oʻrta — 4 soat, Past — 1 ish kuni (09:00–18:00, du–ju, Toshkent = 9 ish soati).
  30 daqiqadan kam qolsa — warning, oʻtsa — danger (ikonka + soʻz).
- «Mijoz javobi kutilmoqda»: 3 kundan keyin eslatma, 7 kundan keyin avtomatik «Hal qilindi». Hal qilingandan keyin mijoz yozsa — avtomatik «Jarayonda».
- Masʼul tayinlash va yopish — Egasi va Qoʻllab-quvvatlash (`support.assign`); javob, ichki eslatma, murojaat yaratish — barcha rollar (`support.work`).

## Qarorlar (sessiya, kichik — hisobotda)
- Muddat yaratilganda hisoblanib saqlanadi; ustuvorlik oʻzgarsa (javob hali yoʻq) — yaratilgan vaqtdan qayta hisoblanadi.
- Kompaniya ERP’dan yuborgan murojaat — ustuvorlik «Oʻrta» (xodim oʻzgartiradi). Ochiqdan toʻgʻridan-toʻgʻri «Yopilgan» yoʻq (avval «Hal qilindi»).
- Yopilgan murojaatga yozib boʻlmaydi (409) — yangi murojaat.
- SLA buzilishi ogohlantirishi — yangi shablon `SUPPORT_SLA_BREACH` (Telegram): masʼulga, masʼulsiz — barcha faol Egasi va Qoʻllab-quvvatlash xodimlariga
  (1-kompaniyadagi xodim yozuvi orqali). Mijozga: `SUPPORT_REPLY`, `SUPPORT_WAITING`, `SUPPORT_AUTO_RESOLVED` (Telegram — murojaatchiga; SMS —
  provayder ulanmagan). Hammasi SA4 navbati orqali, faqat `auto-send` yoqilganda.
- Avtomatik tekshiruv (5 daqiqada) — `yuzplus.platform.support.sweep` (standart yoqilgan; xabar yuborish baribir `auto-send` ga bogʻliq).
- Kompaniya tomoni — `/help` («Yangi imkoniyatlar» kaliti; profil sahifasida havola). Menyuga band qoʻshilmadi (UI-1 tasdiqlangan menyu) — egasi soʻrasa.

## Bosqichlar
- **SA5-1 (shu qism):** P18 (`support_ticket`, `support_message` — faqat qoʻshiladi, 4 shablon, outbox qabul qiluvchisi), `SupportRules`,
  `PlatformSupport`, `PlatformSupportController` (`/api/platform/support/*`), `CompanySupportController` (`/api/support/*`), `/admin/support`, `/help`.
- **SA5-2 (egasi qarori kerak):** kompaniya nomidan kirish (faqat koʻrish / tahrirlash egasi ruxsati bilan, audit, vaqt chegarasi).
- Keyin: shablon javoblar menyusi, fayl biriktirish, email/Telegram orqali kelgan murojaatlar va «Kompaniyaga biriktirish», murojaat yaratish oynasi (UI — API tayyor).
