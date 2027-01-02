package uz.yuzplus.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.Part;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.io.Resource;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * Arxitektura qoidasi: fayl yasaydigan (eksport, Excel/ZIP/PDF) yoki faylni oʻqiydigan (import, Excel/CSV oʻqish, koʻchirish)
 * har controller metodi {@link HeavyRequest} bilan belgilangan — chegara handler boʻyicha, URL yozilishiga bogʻliq emas.
 */
class HeavyRequestCoverageTest {

    /** Oxirgi yoʻl boʻlagi: export, export-selected, verify-export, xlsx, order-list.xlsx, zip, pdf. */
    private static final Pattern FILE_OUT = Pattern.compile(".*(export|xlsx|zip|pdf).*");
    /** Multipart POST da faylni oʻqib tahlil qiladigan amallar (rasm/ilova yuklash — emas). */
    private static final List<String> FILE_IN = List.of("read", "preview", "apply", "missing-products", "errors", "runs");

    /** Fayl formatidagi javob turlari ({@code produces}). */
    private static final Pattern FILE_MEDIA = Pattern.compile(".*(pdf|spreadsheet|ms-excel|zip|csv|octet-stream).*");

    /**
     * Ikkilik kirish/chiqish bor, lekin ogʻir emas: saqlangan faylni qaytarish yoki rasm/ilova yuklash (hajm chegarasi
     * multipart sozlamasida), cookie yozish, SSE. Yangi ikkilik endpoint qoʻshilsa — yo {@code @HeavyRequest}, yo shu roʻyxatga
     * sabab bilan (koʻrib chiqiladi). Roʻyxatda mavjud boʻlmagan metod qolmasin.
     */
    private static final Set<String> BINARY_NOT_HEAVY = Set.of(
            // cookie / sessiya
            "AuthController#login", "AuthController#switchCompany", "AuthController#changePassword", "ProfileController#update",
            "SupportSessionController#redeem",
            // SSE
            "NotificationController#stream",
            // rasm/ilova yuklash (saqlash, tahlil yoʻq)
            "SetupController#uploadLogo", "InvoiceTaskController#upload", "TripController#handoverProof", "TripController#photo",
            "TripExpenseController#photo", "TripExpenseController#addDriverPhoto", "MessageController#upload",
            "ProblemReportController#submit", "PaymentController#receiptAdd", "CertificateController#certificateUpload",
            "ExpectedReceiptController#upload",
            // saqlangan faylni qaytarish (yasash yoʻq)
            "CompanyLogoController#logo", "InvoiceTaskController#file", "TripController#proofPhoto", "TripController#onlineReceipt",
            "TripExpenseController#photoView", "TripExpenseController#photoById", "MessageController#file",
            "PaymentController#receiptFile", "CertificateController#certificateFile", "ExpectedReceiptController#file");

    private static boolean binaryType(Type t) {
        if (t instanceof ParameterizedType pt) {
            if (pt.getRawType() == ResponseEntity.class || pt.getRawType() == List.class || pt.getRawType() == Optional.class) {
                return Arrays.stream(pt.getActualTypeArguments()).anyMatch(HeavyRequestCoverageTest::binaryType);
            }
            return binaryType(pt.getRawType());
        }
        if (!(t instanceof Class<?> c)) {
            return false;
        }
        if (c.isArray()) {
            return c == byte[].class || binaryType(c.getComponentType());
        }
        return Resource.class.isAssignableFrom(c) || StreamingResponseBody.class.isAssignableFrom(c)
                || MultipartFile.class.isAssignableFrom(c) || Part.class.isAssignableFrom(c)
                || HttpServletResponse.class.isAssignableFrom(c) || java.io.OutputStream.class.isAssignableFrom(c);
    }

    /** Yoʻl nomidan qatʼi nazar: fayl formatida javob, ikkilik javob turi yoki fayl/oqim parametri. */
    static boolean binaryIo(Method m, RequestMapping rm) {
        if (Arrays.stream(rm.produces()).anyMatch(p -> FILE_MEDIA.matcher(p.toLowerCase(Locale.ROOT)).matches())) {
            return true;
        }
        return binaryType(m.getGenericReturnType()) || Arrays.stream(m.getGenericParameterTypes()).anyMatch(HeavyRequestCoverageTest::binaryType);
    }

    static boolean requiresHeavy(RequestMethod method, String path, boolean multipart) {
        String[] segments = path.toLowerCase().split("/");
        String last = segments.length == 0 ? "" : segments[segments.length - 1];
        if (FILE_OUT.matcher(last).matches()) {
            return true;
        }
        if (method != RequestMethod.POST) {
            return false;
        }
        return Arrays.stream(segments).anyMatch(s -> s.startsWith("import")) || (multipart && FILE_IN.contains(last));
    }

    /**
     * SHARED (kompaniya + server chegarasi) kerakmi: import/koʻchirish (POST, yoʻlda «import» yoki «migration», yoki faylni
     * oʻqiydigan amal), ZIP, yoki bitta hujjatga ({@code {id}}) bogʻlanmagan eksport/xlsx/pdf (ommaviy eksport, hisobot fayli,
     * koʻp hujjatli chop). Qolganlari — bitta hujjat fayli yoki shablon: USER (faqat foydalanuvchi chegarasi).
     */
    static boolean requiresShared(RequestMethod method, String path) {
        String[] segments = path.toLowerCase(Locale.ROOT).split("/");
        String last = segments.length == 0 ? "" : segments[segments.length - 1];
        if (method == RequestMethod.POST && (Arrays.stream(segments).anyMatch(s -> s.contains("import") || s.contains("migration"))
                || FILE_IN.contains(last))) {
            return true;
        }
        if (last.contains("zip")) {
            return true;
        }
        return FILE_OUT.matcher(last).matches() && !path.contains("{id}");
    }

    @Test
    void sharedRuleExamples() {
        assertThat(requiresShared(RequestMethod.GET, "/api/orders/{id}/invoice/pdf")).isFalse();
        assertThat(requiresShared(RequestMethod.GET, "/api/cash-ops/{id}/pdf")).isFalse();
        assertThat(requiresShared(RequestMethod.GET, "/api/orders/{id}/ttn/pdf")).isFalse();
        assertThat(requiresShared(RequestMethod.GET, "/api/products/import-template")).isFalse();
        assertThat(requiresShared(RequestMethod.GET, "/api/orders/{id}/client-docs/zip")).isTrue();
        assertThat(requiresShared(RequestMethod.GET, "/api/reports/sales/export")).isTrue();
        assertThat(requiresShared(RequestMethod.GET, "/api/orders/invoices/pdf")).isTrue();
        assertThat(requiresShared(RequestMethod.POST, "/api/opening-balances/{id}/import")).isTrue();
        assertThat(requiresShared(RequestMethod.POST, "/api/migration/runs/{id}/apply")).isTrue();
    }

    /** Har ogʻir endpoint darajasi qoidaga mos: bitta hujjat — USER, ommaviy/import/koʻchirish/ZIP — SHARED. */
    @Test
    void everyHeavyEndpointHasRightScope() throws Exception {
        List<String> wrong = new ArrayList<>();
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Controller.class));
        int shared = 0;
        for (BeanDefinition bd : scanner.findCandidateComponents("uz.yuzplus")) {
            Class<?> type = ClassUtils.forName(bd.getBeanClassName(), HeavyRequestCoverageTest.class.getClassLoader());
            RequestMapping typeMapping = AnnotatedElementUtils.findMergedAnnotation(type, RequestMapping.class);
            String[] prefixes = typeMapping == null || typeMapping.path().length == 0 ? new String[] {""} : typeMapping.path();
            HeavyRequest typeHeavy = AnnotatedElementUtils.findMergedAnnotation(type, HeavyRequest.class);
            for (Method m : ReflectionUtils.getUniqueDeclaredMethods(type)) {
                RequestMapping rm = AnnotatedElementUtils.findMergedAnnotation(m, RequestMapping.class);
                HeavyRequest heavy = Optional.ofNullable(AnnotatedElementUtils.findMergedAnnotation(m, HeavyRequest.class)).orElse(typeHeavy);
                if (rm == null || heavy == null) {
                    continue;
                }
                RequestMethod[] methods = rm.method().length == 0 ? new RequestMethod[] {RequestMethod.GET, RequestMethod.POST} : rm.method();
                String[] paths = rm.path().length == 0 ? new String[] {""} : rm.path();
                boolean expected = false;
                for (String prefix : prefixes) {
                    for (String path : paths) {
                        for (RequestMethod method : methods) {
                            expected |= requiresShared(method, prefix + path);
                        }
                    }
                }
                boolean actual = heavy.scope() == HeavyRequest.Scope.SHARED;
                if (actual) {
                    shared++;
                }
                if (expected != actual) {
                    wrong.add(type.getSimpleName() + "#" + m.getName() + " → " + (expected ? "SHARED" : "USER"));
                }
            }
        }
        assertThat(wrong).as("@HeavyRequest(scope) qoidaga mos emas").isEmpty();
        assertThat(shared).isGreaterThanOrEqualTo(50);
    }

    @Test
    void ruleExamples() {
        assertThat(requiresHeavy(RequestMethod.GET, "/api/reports/sales/export", false)).isTrue();
        assertThat(requiresHeavy(RequestMethod.GET, "/api/trips/{id}/sheet/pdf", false)).isTrue();
        assertThat(requiresHeavy(RequestMethod.POST, "/api/avg-sales/order-list.xlsx", false)).isTrue();
        assertThat(requiresHeavy(RequestMethod.POST, "/api/prices/grid/import", true)).isTrue();
        assertThat(requiresHeavy(RequestMethod.POST, "/api/reference-prices/read", true)).isTrue();
        assertThat(requiresHeavy(RequestMethod.POST, "/api/migration/runs", true)).isTrue();
        assertThat(requiresHeavy(RequestMethod.GET, "/api/migration/runs", false)).isFalse();
        assertThat(requiresHeavy(RequestMethod.POST, "/api/notifications/{id}/read", false)).isFalse();
        assertThat(requiresHeavy(RequestMethod.POST, "/api/trips/{id}/stops/{stopId}/photos", true)).isFalse();
        assertThat(requiresHeavy(RequestMethod.GET, "/api/products/import/profile", false)).isFalse();
    }

    /** Controller metodi → belgilanganmi (yoʻl: "METHOD /api/..."). */
    private static Map<String, Boolean> endpoints(List<String> missing) throws ClassNotFoundException {
        return endpoints(missing, new TreeSet<>());
    }

    private static Map<String, Boolean> endpoints(List<String> missing, Set<String> exempted) throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Controller.class));
        Map<String, Boolean> all = new TreeMap<>();
        for (BeanDefinition bd : scanner.findCandidateComponents("uz.yuzplus")) {
            Class<?> type = ClassUtils.forName(bd.getBeanClassName(), HeavyRequestCoverageTest.class.getClassLoader());
            RequestMapping typeMapping = AnnotatedElementUtils.findMergedAnnotation(type, RequestMapping.class);
            String[] prefixes = typeMapping == null || typeMapping.path().length == 0 ? new String[] {""} : typeMapping.path();
            boolean typeHeavy = AnnotatedElementUtils.hasAnnotation(type, HeavyRequest.class);
            for (Method m : ReflectionUtils.getUniqueDeclaredMethods(type)) {
                RequestMapping rm = AnnotatedElementUtils.findMergedAnnotation(m, RequestMapping.class);
                if (rm == null) {
                    continue;
                }
                boolean heavy = typeHeavy || AnnotatedElementUtils.hasAnnotation(m, HeavyRequest.class);
                boolean multipart = Arrays.stream(rm.consumes()).anyMatch(c -> c.startsWith("multipart/"));
                String name = type.getSimpleName() + "#" + m.getName();
                boolean binary = binaryIo(m, rm);
                if (binary && BINARY_NOT_HEAVY.contains(name)) {
                    exempted.add(name);
                    binary = false;
                }
                if (binary && !heavy) {
                    missing.add(name + " (ikkilik kirish/chiqish)");
                }
                RequestMethod[] methods = rm.method().length == 0 ? new RequestMethod[] {RequestMethod.GET, RequestMethod.POST} : rm.method();
                String[] paths = rm.path().length == 0 ? new String[] {""} : rm.path();
                for (String prefix : prefixes) {
                    for (String path : paths) {
                        for (RequestMethod method : methods) {
                            String full = prefix + path;
                            all.put(method + " " + full, heavy);
                            if (!heavy && requiresHeavy(method, full, multipart)) {
                                missing.add(method + " " + full + " (" + type.getSimpleName() + "#" + m.getName() + ")");
                            }
                        }
                    }
                }
            }
        }
        return all;
    }

    @Test
    void binaryDetection() throws Exception {
        record Probe() {
            @RequestMapping(path = "/a", method = RequestMethod.GET, produces = "application/pdf")
            void pdf() {}

            @RequestMapping(path = "/b", method = RequestMethod.GET)
            ResponseEntity<byte[]> bytes() {
                return null;
            }

            @RequestMapping(path = "/c", method = RequestMethod.GET)
            void out(HttpServletResponse r) {}

            @RequestMapping(path = "/d", method = RequestMethod.GET)
            void in(List<MultipartFile> f) {}

            @RequestMapping(path = "/e", method = RequestMethod.GET)
            ResponseEntity<StreamingResponseBody> stream() {
                return null;
            }

            @RequestMapping(path = "/f", method = RequestMethod.GET, produces = "application/json")
            List<String> json() {
                return null;
            }
        }
        for (String n : List.of("pdf", "bytes", "out", "in", "stream")) {
            Method m = Arrays.stream(Probe.class.getDeclaredMethods()).filter(x -> x.getName().equals(n)).findFirst().orElseThrow();
            assertThat(binaryIo(m, AnnotatedElementUtils.findMergedAnnotation(m, RequestMapping.class))).as(n).isTrue();
        }
        Method json = Probe.class.getDeclaredMethod("json");
        assertThat(binaryIo(json, AnnotatedElementUtils.findMergedAnnotation(json, RequestMapping.class))).isFalse();
    }

    @Test
    void everyFileEndpointIsHeavy() throws Exception {
        List<String> missing = new ArrayList<>();
        Set<String> exempted = new TreeSet<>();
        Map<String, Boolean> all = endpoints(missing, exempted);
        assertThat(missing).as("@HeavyRequest qoʻyilmagan fayl endpointlari").isEmpty();
        // Istisnolar roʻyxatida eskirgan (endi yoʻq yoki ikkilik boʻlmagan) metod qolmasin
        assertThat(exempted).as("BINARY_NOT_HEAVY").containsExactlyInAnyOrderElementsOf(BINARY_NOT_HEAVY);
        // Yoʻl nomi naqshiga tushmaydigan Excel shablonlari va 1C kodlari
        assertThat(all).containsEntry("GET /api/products/import-template", true)
                .containsEntry("GET /api/opening-import/template", true)
                .containsEntry("GET /api/migration/template", true);
        assertThat(all).hasSizeGreaterThan(100);
        assertThat(all.values().stream().filter(Boolean::booleanValue).count()).isGreaterThanOrEqualTo(87);
        // Excel/CSV/PDF oʻqiydigan yoki yasaydigan, avval roʻyxatdan tashqarida qolganlar
        assertThat(all).containsEntry("POST /api/prices/grid/import", true)
                .containsEntry("POST /api/reference-prices/read", true)
                .containsEntry("POST /api/expected-receipts/import-read", true)
                .containsEntry("POST /api/marking/receipts/{id}/codes/import", true)
                .containsEntry("GET /api/trips/{id}/sheet/pdf", true)
                .containsEntry("GET /api/debts/customers/{id}/act/pdf", true)
                .containsEntry("GET /api/expected-receipts/{id}/act/pdf", true)
                .containsEntry("GET /api/orders/{id}/invoice/pdf", true)
                .containsEntry("POST /api/migration/runs", true)
                .containsEntry("GET /api/migration/runs", false)
                .containsEntry("POST /api/opening-import/apply", true);
    }
}
