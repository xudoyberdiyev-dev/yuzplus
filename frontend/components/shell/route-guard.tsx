"use client";

import { usePathname } from "next/navigation";
import type { ReactNode } from "react";
import { ForbiddenState } from "@/components/ui/system-states";
import { canAny } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";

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

export function RouteGuard({ children }: { children: ReactNode }) {
  const pathname = usePathname();
  const me = useMe();
  if (me.data && !pageAllowed(me.data.permissions, pathname)) {
    return (
      <main className="flex flex-1 items-center justify-center p-6">
        <ForbiddenState />
      </main>
    );
  }
  return <>{children}</>;
}
