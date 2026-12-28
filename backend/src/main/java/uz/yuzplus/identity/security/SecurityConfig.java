package uz.yuzplus.identity.security;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.context.DelegatingSecurityContextRepository;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;
import org.springframework.web.servlet.HandlerExceptionResolver;
import uz.yuzplus.shared.error.YuzplusException;

/**
 * Xavfsizlik (SPEC 13): sessiya httpOnly cookie'da (Spring Session JDBC), CSRF — SPA uchun cookie + sarlavha,
 * har API metodida {@code @PreAuthorize}. Xatolar ProblemDetail ko'rinishida (GlobalExceptionHandler orqali).
 */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
class SecurityConfig {

    static final String SESSION_COOKIE = "YUZPLUS_SESSION";
    static final String MOBILE_LOGIN = "/api/mobile/auth/login";
    static final String MOBILE_PASSWORD = "/api/mobile/auth/password";
    static final String SUPPORT_REDEEM = "/api/auth/support-session";

    @Bean
    SecurityFilterChain api(
            HttpSecurity http,
            SecurityContextRepository contextRepository,
            MobileTokens mobileTokens,
            ScreenKeys screenKeys,
            uz.yuzplus.shared.tenant.PlatformDirectory platformDirectory,
            AuthService authService,
            SessionPermStamp stamps,
            uz.yuzplus.shared.settings.SystemSettings settings,
            java.time.Clock clock,
            uz.yuzplus.shared.feature.Features features,
            uz.yuzplus.identity.company.MaintenanceGate maintenance,
            uz.yuzplus.identity.company.SupportAccess supportAccess,
            org.springframework.web.servlet.LocaleResolver locales,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver resolver)
            throws Exception {
        http.securityContext(c -> c.securityContextRepository(contextRepository))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .csrf(csrf -> csrf.spa()
                        .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                        // Mobil ilova: cookie yoʻq, token sarlavhada — CSRF xavfi yoʻq (brauzer bu sarlavhani oʻzi qoʻshmaydi)
                        .ignoringRequestMatchers(req -> MobileTokens.bearer(req.getHeader("Authorization")) != null)
                        .ignoringRequestMatchers(MOBILE_LOGIN, MOBILE_PASSWORD, "/api/telegram/webhook"))
                // P3: standart sarlavhalar (nosniff, X-Frame-Options DENY, HSTS, Cache-Control) + Referrer-Policy
                .headers(h -> h.referrerPolicy(r -> r.policy(ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN)))
                .httpBasic(b -> b.disable())
                .formLogin(f -> f.disable())
                .logout(l -> l.logoutUrl("/api/auth/logout")
                        .addLogoutHandler(new SupportLogoutHandler(supportAccess))
                        .addLogoutHandler(new LogoutAuditHandler(authService))
                        .logoutSuccessHandler((req, res, auth) -> res.setStatus(204))
                        .deleteCookies(SESSION_COOKIE))
                .authorizeHttpRequests(a -> a.requestMatchers("/api/auth/login", "/api/auth/csrf", "/api/auth/login-info", MOBILE_LOGIN, MOBILE_PASSWORD)
                        .permitAll()
                        // SA5-2: bir martalik token → «Kompaniya nomidan kirish» seansi (token tekshiruvi controllerda)
                        .requestMatchers(org.springframework.http.HttpMethod.POST, SUPPORT_REDEEM)
                        .permitAll()
                        // SA0-5: super admin — alohida kirish (parol + 2FA); har metod @PreAuthorize("@platformAdmins.can(..)") (SA1-1 rol ruxsatlari)
                        .requestMatchers("/api/platform/**")
                        .permitAll()
                        .requestMatchers("/actuator/health/**", "/actuator/info")
                        .permitAll()
                        // V5-5: Telegram bot webhook — sir sarlavhasi bilan tekshiriladi (TelegramController)
                        .requestMatchers(org.springframework.http.HttpMethod.POST, "/api/telegram/webhook")
                        .permitAll()
                        // S1: qolgan actuator (indeks, metrikalar) — faqat tizim xavfsizligi ruxsati bilan
                        .requestMatchers("/actuator/**")
                        .hasAuthority("settings.security")
                        .requestMatchers("/api/openapi/**", "/api/docs/**", "/swagger-ui/**", "/v3/api-docs/**")
                        .permitAll()
                        .requestMatchers("/error")
                        .permitAll()
                        .anyRequest()
                        .authenticated())
                .exceptionHandling(e -> e.authenticationEntryPoint((req, res, ex) ->
                                resolver.resolveException(req, res, null, YuzplusException.unauthorized("auth.unauthorized")))
                        .accessDeniedHandler((req, res, ex) -> resolver.resolveException(req, res, null,
                                ex instanceof CsrfException
                                        ? YuzplusException.forbidden("auth.csrf")
                                        : YuzplusException.forbidden("auth.forbidden"))))
                // SA6-5: texnik ishlar — CSRF va barcha autentifikatsiya filtrlaridan oldin (sessiya / mobil token / ekran kaliti chetlab oʻtmaydi)
                .addFilterBefore(new MaintenanceFilter(maintenance, locales, resolver), org.springframework.security.web.csrf.CsrfFilter.class)
                .addFilterBefore(new MobileTokenFilter(mobileTokens, resolver, platformDirectory, features), BasicAuthenticationFilter.class)
                // TVM-1: televizor ekrani kaliti — faqat /api/screen/** (CSRF: faqat GET)
                .addFilterBefore(new ScreenKeyFilter(screenKeys, resolver, platformDirectory, features), BasicAuthenticationFilter.class)
                // XV-4: mutlaq sessiya muddati va rol ruxsatlari oʻzgarsa — ochiq sessiyani yangilash (parol filtridan oldin)
                .addFilterAfter(new SessionFreshnessFilter(authService, stamps, contextRepository, settings, clock), BasicAuthenticationFilter.class)
                .addFilterAfter(new PasswordChangeRequiredFilter(resolver), SessionFreshnessFilter.class)
                // SA5-2: nomidan kirish seansi — yaroqlilik (har soʻrovda), faqat koʻrish (yozuvchi soʻrov 403), audit
                .addFilterAfter(new SupportSessionFilter(supportAccess, resolver), PasswordChangeRequiredFilter.class);
        return http.build();
    }

    @Bean
    SecurityContextRepository securityContextRepository() {
        return new DelegatingSecurityContextRepository(
                new RequestAttributeSecurityContextRepository(), new HttpSessionSecurityContextRepository());
    }

    /**
     * Kirish {@link AuthService} orqali; bu bean faqat Spring Boot'ning xotiradagi standart foydalanuvchisini
     * (tasodifiy parol bilan) o'chirish uchun.
     */
    @Bean
    UserDetailsService noFormLoginUsers() {
        return username -> {
            throw new UsernameNotFoundException(username);
        };
    }

    /** Sessiya cookie'si: httpOnly, Secure (lokal http'da {@code YUZPLUS_COOKIE_SECURE=false}), SameSite=Lax. */
    @Bean
    CookieSerializer cookieSerializer(@Value("${yuzplus.session.cookie-secure:true}") boolean secure) {
        var serializer = new DefaultCookieSerializer();
        serializer.setCookieName(SESSION_COOKIE);
        serializer.setCookiePath("/");
        serializer.setUseHttpOnlyCookie(true);
        serializer.setUseSecureCookie(secure);
        serializer.setSameSite("Lax");
        return serializer;
    }

    @Bean
    SessionAuthenticationStrategy sessionAuthenticationStrategy() {
        return new ChangeSessionIdAuthenticationStrategy();
    }

    /** {@code {bcrypt}...} — keyinchalik algoritmni almashtirish mumkin, eski xeshlar ishlayveradi. */
    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }
}
