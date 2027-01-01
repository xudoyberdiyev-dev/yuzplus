package uz.yuzplus.identity.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.util.ClassUtils;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * P1 (ishga tushirishga tayyorlash): har API metodida (yoki klassida) {@code @PreAuthorize} bo'lishi shart. Faqat «tizimga kirgan» yetarli
 * bo'lgan joyda ham bu aniq yoziladi ({@code isAuthenticated()}). Istisno — kirishdan oldingi ochiq endpointlar (SecurityConfig permitAll).
 */
class EndpointAuthorizationTest {

    /** Tizimga kirmasdan ochiq: CSRF token, kirish, kirish sahifasi ma'lumoti. */
    private static final Set<String> PUBLIC = Set.of("AuthController#csrf", "AuthController#login", "LoginInfoController#get", "MobileAuthController#login",
            "MobileAuthController#password", "TelegramController#telegramWebhook");

    @Test
    void everyEndpointDeclaresPreAuthorize() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Controller.class));
        List<String> missing = new ArrayList<>();
        List<String> publicSecured = new ArrayList<>();
        Set<String> seenPublic = new HashSet<>();
        int endpoints = 0;
        for (BeanDefinition bd : scanner.findCandidateComponents("uz.yuzplus")) {
            Class<?> type = ClassUtils.forName(bd.getBeanClassName(), getClass().getClassLoader());
            boolean classLevel = AnnotatedElementUtils.hasAnnotation(type, PreAuthorize.class);
            for (Method m : type.getDeclaredMethods()) {
                if (m.isSynthetic() || !AnnotatedElementUtils.hasAnnotation(m, RequestMapping.class)) {
                    continue;
                }
                endpoints++;
                String id = type.getSimpleName() + "#" + m.getName();
                boolean secured = classLevel || AnnotatedElementUtils.hasAnnotation(m, PreAuthorize.class);
                if (PUBLIC.contains(id)) {
                    seenPublic.add(id);
                    if (secured) {
                        publicSecured.add(id);
                    }
                } else if (!secured) {
                    missing.add(id);
                }
            }
        }
        assertThat(endpoints).as("controllerlar topilmadi").isGreaterThan(400);
        assertThat(missing).as("@PreAuthorize yo'q API metodlari").isEmpty();
        assertThat(publicSecured).as("ochiq endpoint @PreAuthorize bilan").isEmpty();
        assertThat(seenPublic).as("PUBLIC ro'yxati eskirgan").isEqualTo(PUBLIC);
    }

    /** Platforma (super admin) API’sida kirishdan oldin ochiq metodlar — faqat {@code permitAll()}. */
    private static final Set<String> PLATFORM_OPEN = Set.of("PlatformController#login", "PlatformController#confirm", "PlatformController#logout",
            "PlatformAccessController#invite", "PlatformAccessController#accept", "PlatformAccessController#forgot", "PlatformAccessController#reset");

    /** {@code /api/platform} ostidagi har metod ruxsatni platforma seansi orqali tekshiradi ({@code @platformAdmins.…}) yoki aniq ochiq roʻyxatda. */
    @Test
    void platformEndpointsUsePlatformAdminsExpression() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Controller.class));
        List<String> wrong = new ArrayList<>();
        Set<String> seenOpen = new HashSet<>();
        int endpoints = 0;
        for (BeanDefinition bd : scanner.findCandidateComponents("uz.yuzplus")) {
            Class<?> type = ClassUtils.forName(bd.getBeanClassName(), getClass().getClassLoader());
            if (!shipped(type)) {
                continue;
            }
            RequestMapping classMapping = AnnotatedElementUtils.findMergedAnnotation(type, RequestMapping.class);
            String[] prefixes = classMapping == null || classMapping.path().length == 0 ? new String[] {""} : classMapping.path();
            PreAuthorize classRule = AnnotatedElementUtils.findMergedAnnotation(type, PreAuthorize.class);
            for (Method m : type.getDeclaredMethods()) {
                RequestMapping mapping = m.isSynthetic() ? null : AnnotatedElementUtils.findMergedAnnotation(m, RequestMapping.class);
                if (mapping == null || !underPlatform(prefixes, mapping.path())) {
                    continue;
                }
                endpoints++;
                String id = type.getSimpleName() + "#" + m.getName();
                String rule = Optional.ofNullable(AnnotatedElementUtils.findMergedAnnotation(m, PreAuthorize.class)).or(() -> Optional.ofNullable(classRule))
                        .map(a -> a.value().strip()).orElse("");
                if (PLATFORM_OPEN.contains(id)) {
                    seenOpen.add(id);
                    if (!rule.equals("permitAll()")) {
                        wrong.add(id + " → " + rule);
                    }
                } else if (!rule.startsWith("@platformAdmins.")) {
                    wrong.add(id + " → " + rule);
                }
            }
        }
        assertThat(endpoints).as("platforma controllerlari topilmadi").isGreaterThan(50);
        assertThat(wrong).as("platforma metodining ruxsat ifodasi @platformAdmins.… emas").isEmpty();
        assertThat(seenOpen).as("PLATFORM_OPEN roʻyxati eskirgan").isEqualTo(PLATFORM_OPEN);
    }

    /** Faqat dasturga kiradigan (main) klasslar: test yordamchi controllerlari (masalan, AnonymousErrorLimitIT) skanerda koʻrinadi, lekin chiqarilmaydi. */
    private static boolean shipped(Class<?> type) {
        return type.getProtectionDomain().getCodeSource().getLocation()
                .equals(uz.yuzplus.YuzplusApplication.class.getProtectionDomain().getCodeSource().getLocation());
    }

    private static boolean underPlatform(String[] prefixes, String[] paths) {
        for (String prefix : prefixes) {
            for (String path : paths.length == 0 ? new String[] {""} : paths) {
                String full = ("/" + prefix + "/" + path).replaceAll("/+", "/");
                if (full.equals("/api/platform") || full.equals("/api/platform/") || full.startsWith("/api/platform/")) {
                    return true;
                }
            }
        }
        return false;
    }
}
