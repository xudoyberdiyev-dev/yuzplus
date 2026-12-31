-- SA0-4 (reja 7a-11): ikkinchi qavat himoyasi — kompaniya baza roli (yz_<sxema>) platforma jadvallariga ruxsatsiz.
-- Xodim → «100+ ID» hisobi, mobil token va Telegram yoʻnaltirishlari (V159/V160 triggerlari) platformaga yozadi: ular
-- funksiya egasi (migratsiya foydalanuvchisi) huquqi bilan bajariladi. Rol yoqilmagan boʻlsa (egasi = chaqiruvchi) —
-- hech narsa oʻzgarmaydi, eski kod ham shunday ishlaydi.
ALTER FUNCTION yuzplus_platform_company(text) SECURITY DEFINER;
ALTER FUNCTION yuzplus_employee_account_ins() SECURITY DEFINER;
ALTER FUNCTION yuzplus_employee_account_upd() SECURITY DEFINER;
ALTER FUNCTION yuzplus_device_route() SECURITY DEFINER;
ALTER FUNCTION yuzplus_telegram_route() SECURITY DEFINER;
