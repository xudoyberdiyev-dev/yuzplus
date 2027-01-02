package uz.yuzplus.shared.web;

import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** XV-15: ogʻir soʻrovlar uchun foydalanuvchi boʻyicha chastota cheklovi. */
@Configuration
class RateLimitConfig implements WebMvcConfigurer {

    private final RateLimits limits;
    private final ObjectProvider<PlatformPrincipal> platform;
    private final HeavyConcurrency.Limits heavy;

    /** Bir vaqtdagi ogʻir soʻrovlar chegaralari — {@code yuzplus.heavy.*} (env {@code YUZPLUS_HEAVY_*}), standart {@link HeavyRequestLimit}. */
    RateLimitConfig(RateLimits limits, ObjectProvider<PlatformPrincipal> platform,
            @Value("${yuzplus.heavy.user-concurrent:" + HeavyRequestLimit.CONCURRENT + "}") int perUser,
            @Value("${yuzplus.heavy.company-concurrent:" + HeavyRequestLimit.COMPANY_CONCURRENT + "}") int perCompany,
            @Value("${yuzplus.heavy.server-soft:" + HeavyRequestLimit.SERVER_SOFT + "}") int serverSoft,
            @Value("${yuzplus.heavy.server-hard:" + HeavyRequestLimit.SERVER_HARD + "}") int serverHard) {
        this.limits = limits;
        this.platform = platform;
        this.heavy = new HeavyConcurrency.Limits(perUser, perCompany, serverSoft, serverHard);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // Yoʻl boʻyicha filtr yoʻq: ogʻirlik handler annotatsiyasidan ({@link HeavyRequest}) aniqlanadi
        // Super admin kaliti sessiyadan (PlatformPrincipal); bean boʻlmasa — platforma soʻrovlari IP boʻyicha
        registry.addInterceptor(new HeavyRequestLimit(limits, new HeavyConcurrency(heavy),
                request -> platform.getIfAvailable(() -> r -> Optional.empty()).currentAccount(request)));
    }
}
