package uz.yuzplus.identity.employee;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.CurrentActor;

/**
 * Xodim tanlash ro'yxati (masalan, mahsulotning ta'minot mas'uli, reys haydovchisi): faqat faol xodimlar, faqat ism va rol —
 * login, telefon va holat yuborilmaydi. Filial doirasi saqlanadi; «barcha filiallar» xodimlari (rol doirasi boʻyicha ham) har
 * filialda ({@link Employees#options}).
 */
@RestController
@RequestMapping("/api/employee-lookup")
@Tag(name = "employees", description = "Xodimlar")
class EmployeeLookupController {

    record EmployeeOption(long id, String fullName, String roleCode, String roleName) {}

    private final Employees employees;
    private final CurrentActor currentActor;

    EmployeeLookupController(Employees employees, CurrentActor currentActor) {
        this.employees = employees;
        this.currentActor = currentActor;
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('clients.view', 'suppliers.view', 'products.view', 'receipt.view', 'staff.view')")
    @Operation(summary = "Faol xodimlar (tanlash uchun)")
    List<EmployeeOption> list(
            @Parameter(description = "Faqat shu filial xodimlari (va «barcha filiallar» xodimlari); filialga ruxsat boʻlmasa — boʻsh roʻyxat")
            @RequestParam(required = false) Long branchId) {
        var actor = currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
        return employees.options(actor, branchId).stream()
                .filter(e -> "ACTIVE".equals(e.status()))
                .map(e -> new EmployeeOption(e.id(), e.fullName(), e.roleCode(), e.roleName()))
                .toList();
    }
}
