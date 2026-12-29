-- Server xatolari jurnali: kirishsiz (autentifikatsiyasiz) soʻrov xatolari belgisi — monitoring ularni alohida sanaydi.
-- Orqaga mos: standart false, eski kod ustunni bilmasa ham yozadi.
ALTER TABLE system_error ADD COLUMN anonymous BOOLEAN NOT NULL DEFAULT false;
