package uz.yuzplus.notification;

/**
 * YAI 2-qism: tillar boʻyicha qoʻllanma indekslari. uz-Latn va uz-Cyrl — bitta indeks (qidiruv kirillni lotinga oʻtkazadi);
 * ru — ruscha tarjima ({@code assistant/manual.ru.json}, tarjimasi yoʻq parcha oʻzbekcha qoladi).
 */
record AssistantManuals(AssistantManual uz, AssistantManual ru) {

    AssistantManual forLanguage(String language) {
        return "ru".equals(language) ? ru : uz;
    }
}
