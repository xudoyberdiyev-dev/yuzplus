package uz.yuzplus.integration.connection;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import uz.yuzplus.integration.connection.AslBelgisiClient.CodeInfo;
import uz.yuzplus.integration.connection.AslBelgisiClient.ProviderException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * INT-1: {@code POST /public/api/cod/public/codes} soʻrov/javob maydonlari — BITTA joyda.
 *
 * <p>TODO(PDF): xTrace Open API v1.45.0 PDF’ining 10-boʻlimi (kodlar) bu muhitda ochilmadi (22.12–23.12). Quyidagi nomlar —
 * TAXMIN (CRPT oilasidagi API’larga oʻxshatib), rasmiy hujjat bilan tasdiqlanadi. Shuning uchun talqin xavfsiz tomonga:
 * maydon topilmasa yoki shakl tanish boʻlmasa — kod «tekshirib boʻlmadi» (hech qachon «toʻgʻri» emas); «topilmadi» faqat
 * aniq belgida (found=false yoki xato kodida NOT_FOUND).
 */
final class CodeFields {

    private CodeFields() {}

    /** TODO(PDF): soʻrov tanasi {@code {"codes": [...]}}. */
    static final String REQUEST_CODES = "codes";

    /** Javob roʻyxati: ildizning oʻzi massiv yoki shu maydonlardan biri (ichma-ich {@code data} — bir marta). */
    static final List<String> LIST_FIELDS = List.of("codes", "data", "items", "result", "content", "codesInfo");
    static final List<String> CODE_FIELDS = List.of("code", "cis", "codeValue", "markingCode", "uit", "sscc");
    static final List<String> FOUND_FIELDS = List.of("found", "exists", "isFound");
    static final List<String> ERROR_FIELDS = List.of("errorCode", "error", "errorMessage");
    static final List<String> STATUS_FIELDS = List.of("status", "codeStatus", "state");
    static final List<String> OWNER_FIELDS = List.of("ownerTin", "ownerInn", "ownerTIN", "owner_tin", "participantTin", "participantInn");
    static final List<String> GTIN_FIELDS = List.of("gtin", "productGtin");

    static List<CodeInfo> parse(JsonMapper json, String body) {
        JsonNode root;
        try {
            root = json.readTree(body == null || body.isBlank() ? "[]" : body);
        } catch (RuntimeException e) {
            throw new ProviderException("integration.providerError", "json");
        }
        JsonNode list = list(root, 0);
        if (list == null) {
            // tanish boʻlmagan shakl — barcha kodlar «tekshirib boʻlmadi» boʻladi (chaqiruvchida)
            throw new ProviderException("integration.providerError", "shape");
        }
        List<CodeInfo> out = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            JsonNode item = list.get(i);
            if (item == null || !item.isObject()) {
                continue;
            }
            Optional<String> code = text(item, CODE_FIELDS).map(CodeFields::normalize).filter(s -> !s.isEmpty());
            if (code.isEmpty()) {
                continue;
            }
            Optional<Boolean> found = FOUND_FIELDS.stream().filter(f -> item.has(f) && item.get(f).isBoolean()).map(f -> item.get(f).booleanValue())
                    .findFirst();
            if (found.isEmpty() && text(item, ERROR_FIELDS).map(e -> e.toUpperCase(Locale.ROOT).contains("NOT_FOUND")).orElse(false)) {
                found = Optional.of(false);
            }
            Optional<String> status = text(item, STATUS_FIELDS).map(s -> s.toUpperCase(Locale.ROOT));
            Optional<String> owner = text(item, OWNER_FIELDS).or(() -> nested(item, "owner", "tin"));
            Optional<String> gtin = text(item, GTIN_FIELDS).or(() -> nested(item, "product", "gtin"));
            out.add(new CodeInfo(code.get(), found, status, owner, gtin));
        }
        return out;
    }

    private static JsonNode list(JsonNode node, int depth) {
        if (node == null) {
            return null;
        }
        if (node.isArray()) {
            return node;
        }
        if (!node.isObject() || depth > 1) {
            return null;
        }
        for (String f : LIST_FIELDS) {
            if (node.has(f)) {
                JsonNode found = list(node.get(f), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static Optional<String> text(JsonNode node, List<String> fields) {
        for (String f : fields) {
            JsonNode v = node.get(f);
            if (v != null && v.isValueNode() && !v.isNull()) {
                String s = v.asString();
                if (s != null && !s.isBlank()) {
                    return Optional.of(s.trim());
                }
            }
        }
        return Optional.empty();
    }

    private static Optional<String> nested(JsonNode node, String object, String field) {
        JsonNode o = node.get(object);
        return o != null && o.isObject() ? text(o, List.of(field)) : Optional.empty();
    }

    /** Qavslar olib tashlanadi, GS (0x1D) dan keyingi kripto-dum kesiladi. */
    static String normalize(String code) {
        String s = code.replace("(", "").replace(")", "");
        int gs = s.indexOf('\u001d');
        return (gs >= 0 ? s.substring(0, gs) : s).trim();
    }
}
