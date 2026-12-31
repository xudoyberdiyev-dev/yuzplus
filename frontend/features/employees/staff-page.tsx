"use client";

import { useRouter } from "next/navigation";
import { useTranslations } from "next-intl";
import { ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { TariffLimitNotice } from "@/features/organization/tariff-limits";
import { useWarehouses } from "@/features/organization/api";
import { ApiError } from "@/lib/api/client";
import { useBranches, useEmployees } from "./api";
import { StaffManager } from "./staff-manager";

/** «Sozlamalar → Xodimlar» (prototip AdminStaff → WizStaff sahifa rejimi): qator bosilsa — xodim kartasi. */
export function StaffPage() {
  const t = useTranslations("employees");
  const router = useRouter();
  // XB1 (egasi 01.12): tepadagi filial tanlagichi boʻyicha («Barcha filiallar» — hammasi)
  const list = useEmployees("selected");
  const branches = useBranches();
  const warehouses = useWarehouses();
  if (list.error instanceof ApiError && list.error.isForbidden) return <ForbiddenState description={t("forbidden")} />;
  if (branches.error) return <ErrorState error={branches.error} onRetry={() => branches.refetch()} />;
  return (
    <>
      <TariffLimitNotice kind="users" className="mb-4" />
      <StaffManager
        page
        branches={(branches.data ?? []).map((b) => ({ id: b.id, name: b.name }))}
        warehouses={(warehouses.data ?? []).map((w) => ({ id: w.id, branchId: w.branchId, name: w.name }))}
        onOpenEmp={(e) => router.push(`/settings/employees/${e.id}`)}
      />
    </>
  );
}
