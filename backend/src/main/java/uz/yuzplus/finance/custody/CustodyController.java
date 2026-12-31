package uz.yuzplus.finance.custody;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.finance.CustodyJournal;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;

/** V2-M4-2: javobgarlik jurnali — kim qoʻlida qancha pul (haydovchi, online, kassa) va har harakat. Koʻrish — kamomad/kassa nazoratchilari. */
@RestController
@RequestMapping("/api/custody")
@Tag(name = "custody", description = "Javobgarlik jurnali (V2-M4)")
class CustodyController {

    private final Custody custody;
    private final Unallocated unallocated;
    private final WaybillDebts waybillDebts;
    private final CurrentActor currentActor;

    CustodyController(Custody custody, Unallocated unallocated, WaybillDebts waybillDebts, CurrentActor currentActor) {
        this.custody = custody;
        this.unallocated = unallocated;
        this.waybillDebts = waybillDebts;
        this.currentActor = currentActor;
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    @GetMapping("/balances")
    @PreAuthorize("hasAuthority('shortage.view') or hasAuthority('approvals.director')")
    @Operation(summary = "Kim qoʻlida qancha", description = "type boʻyicha (standart DRIVER) 0 dan farqli qoldiqlar, kattasi avval. Faqat jurnaldan.")
    List<Custody.CustodyBalance> balances(@RequestParam(defaultValue = "DRIVER") CustodyJournal.Holder type,
            @RequestParam(required = false) Long branchId) {
        return custody.balances(actor(), type, branchId);
    }

    @GetMapping("/entries")
    @PreAuthorize("hasAuthority('shortage.view') or hasAuthority('approvals.director')")
    @Operation(summary = "Javobgarlik jurnali", description = "Egasi (type + holderId) yoki reys boʻyicha; yangilari avval, 500 tagacha.")
    List<Custody.CustodyEntry> entries(@RequestParam(required = false) CustodyJournal.Holder type, @RequestParam(required = false) Long holderId,
            @RequestParam(required = false) Long branchId, @RequestParam(required = false) Long tripId) {
        return custody.entries(actor(), type, holderId, branchId, tripId);
    }

    @GetMapping("/goods")
    @PreAuthorize("hasAuthority('shortage.view') or hasAuthority('approvals.director')")
    @Operation(summary = "Haydovchilardagi qaytgan tovar",
            description = "Omborga hali qabul qilinmagan yoki kam kelgan vozvrat qatorlari (miqdor, sotuv narxida qiymat), eskisi avval, 500 tagacha.")
    List<Custody.CustodyGoods> goods(@RequestParam(required = false) Long branchId, @RequestParam(required = false) Long driverId) {
        return custody.goods(actor(), branchId, driverId);
    }

    @GetMapping("/unallocated")
    @PreAuthorize("hasAuthority('shortage.view') or hasAuthority('approvals.director')")
    @Operation(summary = "Taqsimlanmagan pullar",
            description = "Mijozdan qabul qilingan, lekin qarz hujjatiga yopilmagan summalar (har hujjat alohida), eskisi avval; minDays — shu kundan koʻp turganlari.")
    List<Unallocated.UnallocatedMoney> unallocated(@RequestParam(required = false) Long branchId, @RequestParam(required = false) Integer minDays) {
        return unallocated.list(actor(), branchId, minDays);
    }

    @GetMapping("/waybills")
    @PreAuthorize("hasAuthority('shortage.view') or hasAuthority('approvals.director')")
    @Operation(summary = "Yuk xatlari boʻyicha qarz",
            description = "Ochiq qarzi bor har sotuv alohida: mijoz turi, mijoz, menejer, kassir, haydovchi, toʻlov turi, qarz; muddati koʻp oʻtgani avval, 500 tagacha.")
    List<WaybillDebts.WaybillDebt> waybills(@RequestParam(required = false) Long branchId, @RequestParam(defaultValue = "false") boolean overdueOnly) {
        return waybillDebts.list(actor(), branchId, overdueOnly);
    }
}
