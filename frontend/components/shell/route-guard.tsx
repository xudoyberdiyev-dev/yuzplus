"use client";

import { usePathname } from "next/navigation";
import type { ReactNode } from "react";
import { Blocks } from "lucide-react";
import { useTranslations } from "next-intl";
import { EmptyState, ForbiddenState } from "@/components/ui/system-states";
import { canAny } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import type { ModuleKey } from "@/features/auth/use-feature";

/**
 * Audit 04.12 (§3): API 403 qaytaradigan, lekin sahifasi boʻsh qolayotgan boʻlimlar — sahifa oʻrniga «Ruxsat yoʻq».
 * Faqat koʻrinish: kalitlar API’dagi koʻrish ruxsati bilan bir xil (biznes ruxsatlari oʻzgarmaydi).
 */
export const PAGE_VIEW: [prefix: string, keys: string[]][] = [
  ["/products", ["products.view", "prices.view"]],
  ["/customers", ["clients.view"]],
  ["/suppliers", ["suppliers.view"]],
  ["/prices", ["prices.view"]],
];

export function pageAllowed(permissions: string[] | undefined, pathname: string): boolean {
  const rule = PAGE_VIEW.find(([p]) => pathname === p || pathname.startsWith(`${p}/`));
  return !rule || canAny(permissions ? { permissions } : undefined, rule[1]);
}

/** KS1-2: kompaniya moduliga tegishli sahifalar («Reysim» veb-paneli — haydovchi ilovasi moduliga bogʻlanmaydi: yetkazish faqat haydovchi orqali) — modul oʻchiq boʻlsa «Modul yoqilmagan» (server ham `module.off` qaytaradi). */
export const PAGE_MODULE: [prefix: string, module: ModuleKey][] = [
  ["/marking", "mod_marking"],
  ["/reserve-codes", "mod_marking"],
  ["/expiry", "mod_batch_expiry"],
  ["/certificates", "mod_pharma"],
  ["/reports/markers", "mod_marking"],
  ["/reports/marking-codes", "mod_marking"],
];

export function pageModuleOff(modules: string[] | undefined, pathname: string): boolean {
  if (modules === undefined) return false;
  const rule = PAGE_MODULE.find(([p]) => pathname === p || pathname.startsWith(`${p}/`));
  return Boolean(rule && !modules.includes(rule[1]));
}

export function RouteGuard({ children }: { children: ReactNode }) {
  const pathname = usePathname();
  const me = useMe();
  const t = useTranslations("ui");
  if (me.data && pageModuleOff(me.data.modules, pathname)) {
    return (
      <main className="flex flex-1 items-center justify-center p-6">
        <EmptyState icon={Blocks} title={t("moduleOff")} description={t("moduleOffHint")} />
      </main>
    );
  }
  if (me.data && !pageAllowed(me.data.permissions, pathname)) {
    return (
      <main className="flex flex-1 items-center justify-center p-6">
        <ForbiddenState />
      </main>
    );
  }
  return <>{children}</>;
}
