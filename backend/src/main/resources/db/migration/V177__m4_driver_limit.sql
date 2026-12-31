-- V2-M4-7: haydovchi javobgarligi limiti — qoʻlidagi pul (javobgarlik jurnali) + tasdiqlanmagan qarzlar shu summadan oshsa,
-- unga yangi reys tuzilmaydi. 0 — oʻchiq (standart; Direktor Sozlamalarda yoqadi).
INSERT INTO app_setting (key, value) VALUES ('driverLimit', 0) ON CONFLICT (key) DO NOTHING;
