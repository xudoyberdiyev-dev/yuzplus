"use client";

import { usePathname, useRouter } from "next/navigation";
import { useEffect, useSyncExternalStore, type ReactNode } from "react";
import { ErrorState, Skeleton } from "@/components/ui/system-states";
import { ApiError } from "@/lib/api/client";
import { useMe } from "./session";

/**
 * Ilova sahifalari faqat sessiya bilan. Yakuniy tekshiruv serverda (har API 401 qaytaradi);
 * bu yerda faqat foydalanuvchini toʻgʻri sahifaga yoʻnaltiramiz.
 */
const noop = () => () => {};

export function AuthGate({ children }: { children: ReactNode }) {
  const me = useMe();
  // Serverda va gidratsiyada — false (HTML mos kelsin), brauzerda keyin — true
  const client = useSyncExternalStore(
    noop,
    () => true,
    () => false,
  );
  const router = useRouter();
  const pathname = usePathname();
  const unauthorized = me.error instanceof ApiError && me.error.isUnauthorized;

  useEffect(() => {
    // Avval kirgan boʻlsa (keshda maʼlumot bor) — sessiya tugagan: kirish sahifasi shuni aytadi.
    if (unauthorized) router.replace(`/login?next=${encodeURIComponent(pathname)}${me.data ? "&reason=session" : ""}`);
    else if (me.data?.mustChangePassword) router.replace("/password");
  }, [unauthorized, me.data, pathname, router]);

  const ready = Boolean(me.data && !me.data.mustChangePassword);
  if (me.error && !unauthorized && !me.data) {
    return (
      <div className="flex h-dvh items-center justify-center p-6">
        <div className="w-full max-w-md">
          <ErrorState onRetry={() => me.refetch()} />
        </div>
      </div>
    );
  }
  // Audit 04.12 (tezlik №2): sahifa soʻrovlari `me` ni kutmasdan parallel boshlanadi — bola komponentlar yashirin
  // holda darhol yuklanadi (bir xil daraxt: `me` kelganda qayta oʻrnatilmaydi), foydalanuvchiga esa skelet koʻrinadi.
  const prefetch = client && !unauthorized && !me.data?.mustChangePassword;
  return (
    <>
      {ready ? null : (
        <div className="flex h-dvh overflow-hidden" aria-busy="true">
          <div className="w-sidebar shrink-0 bg-brand-900" />
          <div className="flex flex-1 flex-col gap-4 p-6">
            <Skeleton className="h-6 w-48" />
            <Skeleton className="w-96" />
          </div>
        </div>
      )}
      {ready || prefetch ? (
        <div className={ready ? "contents" : "hidden"} aria-hidden={ready ? undefined : true}>
          {children}
        </div>
      ) : null}
    </>
  );
}
