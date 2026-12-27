package uz.yuzplus.shared.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** XV-15: ogʻir soʻrovlar uchun foydalanuvchi boʻyicha chastota cheklovi. */
@Configuration
class RateLimitConfig implements WebMvcConfigurer {

    private final RateLimits limits;

    RateLimitConfig(RateLimits limits) {
        this.limits = limits;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // Yoʻl boʻyicha filtr yoʻq: ogʻirlik handler annotatsiyasidan ({@link HeavyRequest}) aniqlanadi
        registry.addInterceptor(new HeavyRequestLimit(limits));
    }
}
