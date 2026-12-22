# SA1 — Platforma xodimlari va rollar (reja, 22.12.2026, sessiya qarori)

Manba: `design/superadmin/Xodimlar va rollar.dc.html` (10-bosqich), `Kirish va 2FA.dc.html` (13-bosqich), `Qoidalar.dc.html`.
Hozirgi holat (SA0-5, 17.12): `platform.platform_admin(account_id, role CHECK ('OWNER'))`, `PlatformAdmins` (TOTP AES-GCM, `inSession()`),
`/api/platform/{login,totp/confirm,me,logout,companies…,audit}` — hamma endpoint faqat `@platformAdmins.inSession()` (rol tekshiruvi yoʻq).

## Rollar va ruxsatlar (dizayn MATRIX, ustunlar: Egasi · Qoʻllab-quvvatlash · Sotuv · Buxgalter)
| Ruxsat (kalit) | O | Q | S | B |
|---|---|---|---|---|
| `home.view` / `home.finance` | ✅/✅ | ✅/— | ✅/✅ | ✅/✅ |
| `companies.view` | ✅ | ✅ | ✅ | ✅ |
| `companies.export` | ✅ | — | ✅ | ✅ |
| `companies.create`, `companies.tariff`, `companies.trial`, `companies.modules` | ✅ | — | ✅ | — |
| `companies.suspend` (toʻxtatish/qayta yoqish) | ✅ | — | — | ✅ |
| `impersonate.view` | ✅ | ✅ | ✅ | ✅ |
| `impersonate.edit` | ✅ | egasi ruxsati bilan | egasi ruxsati bilan | egasi ruxsati bilan |
| `tariffs.view` / `tariffs.edit` | ✅/✅ | — | ✅/— | ✅/— |
| `billing.view` / `billing.manage` | ✅/✅ | — | ✅/— | ✅/✅ |
| `support.work` / `support.assign` | ✅/✅ | ✅/✅ | ✅/— | ✅/— |
| `system.health` | ✅ | faqat koʻrish | — | — |
| `audit.view`, `staff.manage`, `settings.manage` | ✅ | — | — | — |

Matritsa kodda qatʼiy (`PlatformRole` enum → ruxsatlar toʻplami); UI’da tahrirlanmaydi (dizayn: «Rollar ruxsatlari tizimda belgilangan»).

## Bosqichlar
- **SA1-1 backend poydevor:** P6 migratsiya — `platform_admin.role` CHECK → `OWNER|SUPPORT|SALES|ACCOUNTANT`, `status` (`ACTIVE|BLOCKED|INVITED`),
  `full_name`, `phone`, `invited_by`, `blocked_reason`; `platform_backup_code(account_id, code_hash, used_at)`; `platform_invite(token_hash, expires_at 48 soat)`.
  `PlatformRole` + `@platformAdmins.can('companies.create')` — mavjud endpoint’lar ruxsatga oʻtkaziladi (hozirgi OWNER — hammasi). IT: har rol × har endpoint (403/200).
- **SA1-2 xodimlar API:** roʻyxat, taklif (email + rol, havola 48 soat, bir marta), rolni oʻzgartirish (sabab majburiy), bloklash (sabab; seanslar darhol tugaydi),
  2FA’ni qayta oʻrnatish (sabab; keyingi kirishda qayta sozlanadi), seanslar roʻyxati/tugatish. Qoidalar: kamida bitta faol Egasi; oʻzini bloklay olmaydi
  va oʻz rolini oʻzgartira olmaydi. Hammasi `platform_audit` ga (sabab bilan).
- **SA1-3 kirish:** zaxira kodlar (10 ta, `XXXX-XXXX`, faqat xeshi saqlanadi, bir martalik; «N ta kod qoldi» ogohlantirishi), taklif boʻyicha birinchi kirish
  (parol + TOTP sozlash + kodlarni saqlash majburiy), parolni tiklash havolasi (email yuborish — SA4 gacha havola auditga/serverga yoziladi, pochta provayderi egasida),
  30 daqiqa harakatsizlikda seans tugashi (1 daqiqa oldin ogohlantirish).
- **SA1-4 UI:** `/admin/staff` (roʻyxat, xodim paneli: rol ruxsatlari, faol seanslar, oxirgi 5 harakat), taklif/rol/bloklash/2FA modallari, ruxsatlar matritsasi
  varagʻi; menyu bandlari rol boʻyicha; 3 til; vitest + e2e.

## Ochiq savollar (egasiga, ishni toʻxtatmaydi)
1. Taklif va parol tiklash xatlari — qaysi pochta xizmati (SA4: pullik provayder boʻlishi mumkin). Hozircha havola Egasiga ekranda koʻrsatiladi (nusxa olish).
2. «Kompaniya nomidan kirish · tahrirlash» — egasi ruxsati har safar alohidami yoki vaqtinchami (SA5 da hal qilinadi).

## Holat (22.12.2026 14:00 oyna)
- **SA1-1 ✅** (22.12 ertalab). **SA1-2 ✅** P7 (`platform_admin` holat/ism/email/telefon, `platform_invite`, `platform_admin_session`), `PlatformStaffController`
  (`/api/platform/staff…`): roʻyxat, taklif/qayta yuborish/bekor qilish, rol, bloklash/qayta yoqish, 2FA qayta oʻrnatish, seanslar, oxirgi 5 harakat;
  seans kaliti sessiyada (id ga bogʻlanmagan — kompaniyaga kirishda saqlanadi), «kamida bitta faol Egasi» qatorlarni qulflash bilan; `PlatformStaffIT`.
- **SA1-3 ✅** P8 (`platform_backup_code` — HMAC xesh, `platform_password_reset`), zaxira kodlar (ilova ulanganda 10 ta, bir martalik, qayta yaratish — ilova kodi bilan),
  email bilan kirish, 30 daqiqa harakatsizlik, taklifni qabul qilish (`/api/platform/invite/{token}` → parol ≥12 → SETUP → kodlar), parolni tiklash
  (Egasi havola yaratadi — 1 soat; «Parolni unutdim» auditga), kirishdan oldingi endpointlarga chastota cheklovi. Login — email boshidan (`madina.e`), band boʻlsa raqam.
- **SA1-4 ✅** `/admin/staff` (xodimlar + takliflar, amallar sabab bilan, seanslar paneli, «Rollar va ruxsatlar» matritsasi), kirishda zaxira kod,
  kodlar ekrani (saqlash majburiy), `/admin/invite/[token]`, `/admin/reset/[token]`, harakatsizlik ogohlantirishi (varaqlar orasida), kodlar kam qolsa ogohlantirish.
  Menyu bandlari rol boʻyicha. E2E — yoʻq (platforma kirishi TOTP + server kaliti talab qiladi; backend IT lar oqimni qamraydi).
