package uz.yuzplus.integration.opening;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * KOʻCH: «Mahsulotlar» varagʻidagi kod / shtrix-kod / nom → mahsulot. Qoldiq qatori fayldagi mahsulotga shu yerdan bogʻlanadi; oʻtkazib
 * yuborilgan (xatoli) qatorning kodi, shtrix-kodi yoki nomi begona mahsulotga tushib ketmaydi — sababi bilan xato boʻladi.
 * Bazaga bogʻliq emas — birlik testlari bilan.
 */
final class ProductLinks {

    static final ProductLinks NONE = new ProductLinks();

    /**
     * Fayldagi mahsulot qatori: {@code id} — yaratilgan (tekshirishda — vaqtinchalik manfiy) mahsulot; {@code null} — oʻtkazib yuborilgan,
     * {@code reason} — sababi; {@code controlled} — kartadagi «nazoratdagi» belgisi (tekshirishda Seyf qoidasi uchun).
     */
    record Source(String sheet, int row, String code, String name, String maker, List<String> barcodes, Long id, String reason,
            boolean controlled) {}

    /** Bazadagi faol mahsulot. */
    record Card(long id, String name, String maker) {}

    /** Natija: {@code id} — mahsulot; {@code failed} — oʻtkazib yuborilgan qator; ikkalasi ham {@code null} — bir necha mahsulotga mos. */
    record Target(Long id, Source failed) {

        boolean ambiguous() {
            return id == null && failed == null;
        }
    }

    private static final Target AMBIGUOUS = new Target(null, null);

    private final Map<String, Target> codes = new HashMap<>();
    private final Map<String, Target> barcodes = new HashMap<>();
    private final Map<String, Target> names = new HashMap<>();
    private final Map<Long, Source> created = new HashMap<>();

    private ProductLinks() {}

    Target code(String code) {
        return codes.get(code);
    }

    Target barcode(String barcode) {
        return barcodes.get(barcode);
    }

    Target name(String name) {
        return names.get(OpeningImportSheets.key(name));
    }

    /** Fayldagi yaratilgan (tekshirishda — yaratiladigan) mahsulot qatori. */
    Optional<Source> created(long id) {
        return Optional.ofNullable(created.get(id));
    }

    /**
     * @param byBarcode bazadagi (qoʻllashda — hozir yaratilganlar ham) shtrix-kod → mahsulot
     * @param cards bazadagi faol mahsulotlar (nom + ishlab chiqaruvchi boʻyicha qayta yuklangan qatorni tanish uchun)
     */
    static ProductLinks of(List<Source> rows, Map<String, Card> byBarcode, List<Card> cards) {
        ProductLinks links = new ProductLinks();
        Map<String, Set<Card>> fileBarcodes = new HashMap<>();
        Map<String, Set<Long>> byIdentity = new HashMap<>();
        for (Source r : rows) {
            if (r.id() != null) {
                links.created.putIfAbsent(r.id(), r);
                Card c = new Card(r.id(), r.name(), r.maker());
                r.barcodes().forEach(b -> fileBarcodes.computeIfAbsent(b, k -> new HashSet<>()).add(c));
                byIdentity.computeIfAbsent(identity(r.name(), r.maker()), k -> new HashSet<>()).add(r.id());
            }
        }
        cards.forEach(c -> byIdentity.computeIfAbsent(identity(c.name(), c.maker()), k -> new HashSet<>()).add(c.id()));
        Map<Source, Long> resolved = new HashMap<>();
        for (Source r : rows) {
            Long id = r.id() != null ? r.id() : same(r, fileBarcodes, byBarcode, byIdentity);
            if (id != null) {
                resolved.put(r, id);
                r.barcodes().forEach(b -> merge(links.barcodes, b, new Target(id, null)));
            }
        }
        for (Source r : rows) {
            Long id = resolved.get(r);
            Target t = id != null ? new Target(id, null) : new Target(null, r);
            if (!r.code().isEmpty()) {
                merge(links.codes, r.code(), t);
            }
            if (id == null) {
                // Shtrix-kod egasi maʼlum boʻlsa — oʻsha mahsulotniki; aks holda oʻtkazib yuborilgan qatorniki
                r.barcodes().forEach(b -> links.barcodes.putIfAbsent(b, t));
            }
            String name = OpeningImportSheets.key(r.name());
            if (!name.isEmpty()) {
                Set<Long> twins = byIdentity.getOrDefault(identity(r.name(), r.maker()), Set.of());
                merge(links.names, name, id == null && twins.size() == 1 ? new Target(twins.iterator().next(), null) : t);
            }
        }
        return links;
    }

    /**
     * Oʻtkazib yuborilgan qator aslida mavjud mahsulotmi (fayl qayta yuklangan, faylda ikki marta yozilgan): shtrix-kodining yagona egasi
     * va nomi ham bir xil; shtrix-kodsiz qatorda — nomi va ishlab chiqaruvchisi bir xil yagona mahsulot.
     */
    private static Long same(Source r, Map<String, Set<Card>> fileBarcodes, Map<String, Card> byBarcode, Map<String, Set<Long>> byIdentity) {
        Set<Long> ids = new HashSet<>();
        if (r.barcodes().isEmpty()) {
            ids.addAll(byIdentity.getOrDefault(identity(r.name(), r.maker()), Set.of()));
        } else {
            for (String b : r.barcodes()) {
                Set<Card> owners = new HashSet<>(fileBarcodes.getOrDefault(b, Set.of()));
                if (byBarcode.containsKey(b)) {
                    owners.add(byBarcode.get(b));
                }
                for (Card c : owners) {
                    if (!OpeningImportSheets.normName(c.name()).equals(OpeningImportSheets.normName(r.name()))) {
                        return null; // shtrix-kod boshqa nomdagi mahsulotda
                    }
                    ids.add(c.id());
                }
            }
        }
        return ids.size() == 1 ? ids.iterator().next() : null;
    }

    private static void merge(Map<String, Target> map, String key, Target t) {
        map.merge(key, t, (a, b) -> {
            boolean equal = a.id() != null ? a.id().equals(b.id()) : a.failed() != null && b.failed() != null;
            return equal ? a : AMBIGUOUS;
        });
    }

    /** Nom — bazadagi dublikat qoidasi bilan bir xil ({@code product_norm_name}), ishlab chiqaruvchi — maʼlumotnoma kaliti. */
    private static String identity(String name, String maker) {
        return OpeningImportSheets.normName(name) + "|" + OpeningImportSheets.key(maker);
    }
}
