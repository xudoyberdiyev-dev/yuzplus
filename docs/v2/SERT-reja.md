# SERT — «Sertifikatlar» (API shartnomasi va qoidalar)

**Holat (27.12):** backend va OpenAPI tayyor (V206), testlar: `CertificateIT`, `CertificatesTest`, `TenantIsolationIT`; ekran — B oqim (`ish/b-sertifikat-ui`).

Talab: `PLAN.md` → SERT; namuna: `design/sertifikat/1-royxat.png`, `2-yuklash.png`. Backend: `inventory/certificate/`, V206.

**Yopiq/ochiq:** hamma endpoint `new_features` kaliti VA `mod_pharma` moduli yoqilganda ishlaydi (aks holda 403 `feature.off` / `module.off`).
**Ruxsat:** koʻrish — `stock.view`; yuklash/almashtirish — `certificates.manage` (yangi; Direktor, Bosh administrator, Ombor mudiri).
**Doira:** qoldiq va partiyalar — filial doirasida (partiya shu filial omboriga kirgan boʻlsa koʻrinadi); sertifikat oʻzi — hamma filialga. Narx va tannarx javobda yoʻq.

## Roʻyxat
`GET /api/certificates`
| Parametr | Izoh |
|---|---|
| `tab` | `ALL` (standart) · `NONE` (yoʻq) · `EXPIRING` (muddati yaqin) · `EXPIRED` (oʻtgan) · `OK` (bor) |
| `inStock` | `true` (standart) — omborda bor; `false` — qoldigʻi 0 ham |
| `branchId`, `warehouseId` (koʻp), `supplierId` (koʻp; 0 — yetkazib beruvchisiz) | filtr |
| `q` | dori nomi/kodi, partiya yoki sertifikat raqami |
| `nearDays` | «muddati yaqin» chegarasi, standart 30 (1…365) |
| `page` (0 dan), `size` (standart 25, ≤ 200) | sahifalash |

Javob `CertificatePage`: `items[]`, `total` (tanlangan tab), `page`, `size`, `counts {all, none, expiring, expired, ok}` (filtr va qidiruv bilan, tabsiz).
`CertificateRow`: `batchId, productId, productCode, productName, batchNumber, bonus, expiryDate` (9999-12-31 — muddatsiz), `docType` (`KR`/`BQ`), `docId?`, `docNumber?`, `docDate?`, `supplier?`, `qty`, `status` (`NONE|EXPIRING|EXPIRED|OK`), `certificate?`.
`certificate` = `CertificateInfo`: `id, number, issuer, issuedOn, validUntil, daysLeft` (manfiy — oʻtgan), `fileName, contentType, sizeBytes, uploadedBy, uploadedAt`.
Tartib: yoʻq → muddati oʻtgan → yaqin → bor; ichida yangi kirim birinchi.

`GET /api/certificates/options?branchId=` → `{warehouses:[{id,name}], suppliers:[{id,name}]}` — filtrlar uchun (faqat filial doirasida).

## Yuklash oynasi
- `GET /api/certificates/products?q=` (`certificates.manage`) → ≤ 30 ta `[{id, code, name}]` — partiyasi bor dorilar.
- `GET /api/certificates/products/{productId}/batches` (`certificates.manage`) → `[{batchId, number, bonus, expiryDate, qty, status, certificateNumber?}]`, qoldigʻi borlar birinchi, ≤ 200.
- `POST /api/certificates` (`certificates.manage`, `multipart/form-data`) → 201 `{id}`. Maydonlar: `productId`, `batchId` (takrorlanadi, 1…50), `number` (≤ 64), `issuer` (≤ 200), `issuedOn`, `validUntil` (YYYY-MM-DD), `file`.
  Almashtirish — xuddi shu soʻrov: partiyaning oldingi sertifikati tarixga oʻtadi.

## Koʻrish
- `GET /api/certificates/batches/{batchId}` (`stock.view`) → `CertificateBatchCard`: `row` (`CertificateRow`), `batches[]` (amaldagi sertifikat biriktirilgan partiya raqamlari), `history[]` — `{certificate, replacedAt, replacedBy}` (oldingilari, yangisi birinchi).
- `GET /api/certificates/{id}/file?download=false` (`stock.view`) → fayl; `download=true` — «attachment».

## Xato kalitlari (400, boshqasi koʻrsatilgan)
`certificate.batchesRequired`, `certificate.tooManyBatches`, `certificate.batchProductMismatch`, `certificate.numberRequired`, `certificate.numberTooLong`, `certificate.issuerRequired`, `certificate.issuerTooLong`, `certificate.issuedRequired`, `certificate.validRequired`, `certificate.issuedInFuture`, `certificate.validBeforeIssued`, `certificate.validTooFar` (2100-yildan keyin), `certificate.historyLimit` (409 — partiyada 20 ta almashtirish), `certificate.fileRequired`, `certificate.fileTooLarge` (10 MB), `certificate.fileType` (PDF/JPG/PNG, mazmun boʻyicha), `certificate.alreadyAttached` (409 — xuddi shu sertifikat allaqachon biriktirilgan, masalan ikki marta bosilganda), `error.notFound` (404).

## Qoidalar
- Bonus («-B») partiya asl seriya sertifikatini oladi (avval shu kirim qatoridagi asl partiya, boʻlmasa shu dorining bir xil raqamli partiyasi); bonus tanlab yuklansa ham sertifikat asl partiyaga yoziladi. Asl partiyasi yoʻq bonus — oʻziniki; asl partiya keyin kirib, unga sertifikat yuklansa — bonusning oʻz sertifikati tarixga oʻtadi.
- Har partiyada bitta amaldagi sertifikat (bazada UNIQUE), eskilari tarixda; sertifikat va fayl oʻzgartirilmaydi/oʻchirilmaydi; audit `certificate.upload`.
- Sertifikat yoʻqligi yoki muddati oʻtgani savdoni toʻxtatmaydi; qoldiq va pulga tegmaydi.
