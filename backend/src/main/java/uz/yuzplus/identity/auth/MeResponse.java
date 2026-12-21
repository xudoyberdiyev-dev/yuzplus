package uz.yuzplus.identity.auth;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import uz.yuzplus.identity.security.YuzplusPrincipal;

/** Joriy foydalanuvchi: frontend menyu va tugmalarni {@code permissions} bo'yicha ko'rsatadi (yakuniy qaror serverda). */
record MeResponse(
        long id,
        String login,
        String fullName,
        RoleRef role,
        @Schema(nullable = true, description = "Asosiy filial; null — biriktirilmagan") Long branchId,
        boolean mustChangePassword,
        @Schema(description = "Barcha filiallar ma'lumotini ko'radi") boolean allBranches,
        List<String> permissions,
        @Schema(description = "SA0-1: kompaniyada yoqilgan kalitlar (masalan «new_features») — frontend useFeature()") List<String> features,
        @Schema(description = "KS1: kompaniyada yoqilgan modullar (masalan «mod_marking») — frontend useModule()") List<String> modules,
        @Schema(description = "KS3: kompaniya atamasi — matnlardagi «dori» shu soʻzga almashadi", allowableValues = {"dori", "tovar",
                "mahsulot"}) String term,
        @Schema(nullable = true, description = "SA0-3: joriy kompaniya") CompanyRef company,
        @Schema(description = "SA0-3: «100+ ID» faol aʼzoliklari soni; 2 va undan koʻp — kompaniya tanlash/almashtirish") int companies) {

    record CompanyRef(long id, String name) {}

    record RoleRef(String code, String name,
            @Schema(description = "Bosh sahifa turi (Rollar matritsasidan)", allowableValues = {"director", "branch", "operator", "purchase",
                    "keeper", "cashier", "accountant", "picker", "marker", "driver"}) String home) {}

    static MeResponse of(YuzplusPrincipal p, String home, List<String> features, List<String> modules, String term, CompanyRef company,
            int companies) {
        return new MeResponse(p.id(), p.login(), p.fullName(), new RoleRef(p.roleCode(), p.roleName(), home), p.branchId(),
                p.mustChangePassword(), p.allBranches(), p.permissions().stream().sorted().toList(),
                List.copyOf(features), List.copyOf(modules), term, company, companies);
    }
}
