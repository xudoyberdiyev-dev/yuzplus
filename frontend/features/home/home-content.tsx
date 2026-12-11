"use client";

import { Construction } from "lucide-react";
import { useTranslations } from "next-intl";
import dynamic from "next/dynamic";
import { EmptyState, Skeleton } from "@/components/ui/system-states";
import { useMe } from "@/features/auth/session";
import { SetupBanner } from "@/features/setup/setup-banner";

// Audit 04.12 (tezlik №1): har rol faqat oʻz panelini yuklaydi — bosh sahifa JS ~425 KB → ~230 KB.
function Loading() {
  return (
    <div className="flex flex-col gap-4" aria-busy="true">
      <Skeleton className="h-8 w-1/3" />
      <Skeleton className="h-28 w-full" />
      <Skeleton className="h-64 w-full" />
    </div>
  );
}
const CashierPanel = dynamic(() => import("@/features/cash/cashier-panel").then((m) => m.CashierPanel), { loading: Loading });
const AccountantHome = dynamic(() => import("@/features/home/accountant-home").then((m) => m.AccountantHome), { loading: Loading });
const BranchHome = dynamic(() => import("@/features/home/branch-home").then((m) => m.BranchHome), { loading: Loading });
const DirectorHome = dynamic(() => import("@/features/home/director-home").then((m) => m.DirectorHome), { loading: Loading });
const OperatorHome = dynamic(() => import("@/features/home/operator-home").then((m) => m.OperatorHome), { loading: Loading });
const PurchaserHome = dynamic(() => import("@/features/home/purchaser-home").then((m) => m.PurchaserHome), { loading: Loading });
const DriverPage = dynamic(() => import("@/features/orders/driver-page").then((m) => m.DriverPage), { loading: Loading });
const MarkingPage = dynamic(() => import("@/features/orders/marking-page").then((m) => m.MarkingPage), { loading: Loading });
const MonitorPage = dynamic(() => import("@/features/orders/monitor-page").then((m) => m.MonitorPage), { loading: Loading });
const PickingPage = dynamic(() => import("@/features/orders/picking-page").then((m) => m.PickingPage), { loading: Loading });

/** Bosh sahifa rolga qarab (SPEC 8): Kassir — Kassir paneli; Direktor/Admin/Buxgalter/Filial rahbari — koʻrsatkichlar bosh sahifasi; Operator — oʻz savdosi; Xarid — kirimlar, YB qarzi, bonus; boshqa rollar sahifalari 10-bosqichda qoʻshiladi. */
export function HomeContent() {
  const t = useTranslations("home");
  const me = useMe();
  // Bosh sahifa turi rol sozlamasidan (Rollar matritsasi → «Bosh sahifa»); nusxa rollar ham shunga ergashadi
  const home = me.data?.role.home;
  if (home === "cashier") return <CashierPanel />;
  // Prototip: ombor rollari uchun bosh sahifa — oʻz paneli
  if (home === "keeper") return <MonitorPage />;
  if (home === "picker") return <PickingPage />;
  if (home === "marker") return <MarkingPage />;
  if (home === "driver") return <DriverPage />;
  if (home === "operator" || home === "purchase")
    return (
      <>
        <div className="mb-6 empty:hidden">
          <SetupBanner />
        </div>
        {home === "operator" ? <OperatorHome /> : <PurchaserHome />}
      </>
    );
  if (home === "director" || home === "accountant" || home === "branch")
    return (
      <>
        <div className="mb-6 empty:hidden">
          <SetupBanner />
        </div>
        {home === "branch" ? <BranchHome /> : home === "accountant" ? <AccountantHome /> : <DirectorHome />}
      </>
    );
  return (
    <>
      <h1 className="text-page-title">{t("title")}</h1>
      <div className="mt-6 empty:hidden">
        <SetupBanner />
      </div>
      <div className="mt-6 rounded-card border border-border bg-surface">
        <EmptyState icon={Construction} title={t("placeholderTitle")} description={t("placeholderDescription")} />
      </div>
    </>
  );
}
