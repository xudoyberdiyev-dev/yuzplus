-- Server xatolari jurnali: kirishsiz (autentifikatsiyasiz) soʻrov xatolari belgisi — monitoring ularni alohida sanaydi.
-- occurrences — bitta yozuvga birlashtirilgan urinishlar soni (kirishsiz takrorlar va chegaradan ortiqlar; boshqalarda 1).
-- Orqaga mos: standart qiymatlar bor, eski kod ustunlarni bilmasa ham yozadi.
ALTER TABLE system_error ADD COLUMN anonymous BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE system_error ADD COLUMN occurrences INT NOT NULL DEFAULT 1 CHECK (occurrences >= 1);
