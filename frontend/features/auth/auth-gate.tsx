"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { usePathname, useRouter } from "next/navigation";
import { useEffect, type ReactNode } from "react";
import { ErrorState, Skeleton } from "@/components/ui/system-states";
import { LEGAL_ADMIN_PERMISSION, LegalGate } from "@/features/legal/legal-gate";
import { MaintenanceNotice } from "@/features/maintenance/maintenance-notice";
import { ApiError } from "@/lib/api/client";
import type { MaintenanceInfo } from "@/lib/api/errors";
import { MAINTENANCE_KEY } from "@/lib/api/query-client";
import { useMe } from "./session";

/**
 * Ilova sahifalari faqat sessiya bilan. Yakuniy tekshiruv serverda (har API 401 qaytaradi);
 * bu yerda faqat foydalanuvchini toʻgʻri sahifaga yoʻnaltiramiz.
 */
export function AuthGate({ children }: { children: ReactNode }) {
  const me = useMe();
  const qc = useQueryClient();
  // SA6-5: global holat (har qanday soʻrovning 503 `maintenance.active` xatosidan) — keshdagi `me` boʻlsa ham ustun
  const maintenance = useQuery<MaintenanceInfo | null>({
    queryKey: MAINTENANCE_KEY,
    queryFn: () => null,
    enabled: false,
    initialData: null,
    staleTime: Infinity,
    gcTime: Infinity,
  });
  const router = useRouter();
  const pathname = usePathname();
  const unauthorized = me.error instanceof ApiError && me.error.isUnauthorized;

  useEffect(() => {
    // Avval kirgan boʻlsa (keshda maʼlumot bor) — sessiya tugagan: kirish sahifasi shuni aytadi.
    if (unauthorized) router.replace(`/login?next=${encodeURIComponent(pathname)}${me.data ? "&reason=session" : ""}`);
    else if (me.data?.mustChangePassword) router.replace("/password");
  }, [unauthorized, me.data, pathname, router]);

  if (maintenance.data) {
    return (
      <div className="flex h-dvh items-center justify-center bg-background p-6">
        <MaintenanceNotice
          info={maintenance.data}
          onRetry={() => {
            qc.setQueryData(MAINTENANCE_KEY, null);
            void me.refetch();
          }}
        />
      </div>
    );
  }
  if (me.data && !me.data.mustChangePassword) {
    // SA6-6: yangi hujjat versiyasi — administratorga qabul oynasi (versiya boʻlmasa hech narsa chiqmaydi)
    return (
      <LegalGate admin={me.data.permissions.includes(LEGAL_ADMIN_PERMISSION)} fullName={me.data.fullName}>
        {children}
      </LegalGate>
    );
  }
  if (me.error && !unauthorized) {
    // SA6-5: texnik ishlar — dizayn J sahifasi (administrator matni va davr), «Yuklab boʻlmadi» emas
    const info = me.error instanceof ApiError ? me.error.maintenance : undefined;
    return (
      <div className="flex h-dvh items-center justify-center bg-background p-6">
        {info ? (
          <MaintenanceNotice info={info} onRetry={() => void me.refetch()} />
        ) : (
          <div className="w-full max-w-md">
            <ErrorState onRetry={() => me.refetch()} />
          </div>
        )}
      </div>
    );
  }
  return (
    <div className="flex h-dvh overflow-hidden" aria-busy="true">
      <div className="w-sidebar shrink-0 bg-brand-900" />
      <div className="flex flex-1 flex-col gap-4 p-6">
        <Skeleton className="h-6 w-48" />
        <Skeleton className="w-96" />
      </div>
    </div>
  );
}
