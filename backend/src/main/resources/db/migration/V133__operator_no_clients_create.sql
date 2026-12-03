-- V1T-2(b) (egasi 03.12.2026): Operator mijozlar sahifasini koʻradi, lekin yangi mijoz qoʻsha olmaydi.
-- Faqat OPERATOR rolidan 'clients.create' olinadi (amaldagi va standart matritsa); boshqa rollarga taʼsir yoʻq.
DELETE FROM role_permission
WHERE role_id IN (SELECT id FROM role WHERE code = 'OPERATOR') AND permission_key = 'clients.create';
DELETE FROM role_permission_default
WHERE role_id IN (SELECT id FROM role WHERE code = 'OPERATOR') AND permission_key = 'clients.create';
