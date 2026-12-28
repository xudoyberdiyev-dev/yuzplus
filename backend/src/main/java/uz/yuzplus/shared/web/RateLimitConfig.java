package uz.yuzplus.shared.web;

import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** XV-15: ogʻir soʻrovlar uchun foydalanuvchi boʻyicha chastota cheklovi. */
@Configuration
class RateLimitConfig implements WebMvcConfigurer {

    private final RateLimits limits;
    private final ObjectProvider<PlatformPrincipal> platform;

    RateLimitConfig(RateLimits limits, ObjectProvider<PlatformPrincipal> platform) {
        this.limits = limits;
        this.platform = platform;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // Yoʻl boʻyicha filtr yoʻq: ogʻirlik handler annotatsiyasidan ({@link HeavyRequest}) aniqlanadi
        // Super admin kaliti sessiyadan (PlatformPrincipal); bean boʻlmasa — platforma soʻrovlari IP boʻyicha
        registry.addInterceptor(new HeavyRequestLimit(limits,
                request -> platform.getIfAvailable(() -> r -> Optional.empty()).currentAccount(request)));
    }
}
