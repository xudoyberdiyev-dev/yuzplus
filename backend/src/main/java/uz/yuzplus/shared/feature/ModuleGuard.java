package uz.yuzplus.shared.feature;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * KS1-2: modulga tegishli API’lar — modul oʻchiq kompaniyada 403 {@code module.off} (maʼlumot oʻchmaydi, faqat yopiladi).
 * Haydovchi ilovasi ({@link CompanyModule#DRIVER_APP}) — mobil token filtri va mobil kirishda tekshiriladi.
 */
@Configuration
class ModuleGuard implements WebMvcConfigurer {

    /** Yoʻl → modul (Spring yoʻl naqshlari). */
    static final Map<CompanyModule, List<String>> PATHS = Map.of(
            CompanyModule.MARKING, List.of("/api/marking/**", "/api/reserve-codes/**"));

    private final Features features;

    ModuleGuard(Features features) {
        this.features = features;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        PATHS.forEach((module, patterns) -> registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                features.require(module);
                return true;
            }
        }).addPathPatterns(patterns));
    }
}
