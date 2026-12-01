import { TopBar } from "@/components/shell/topbar";
import { KpiPage } from "@/features/kpi/kpi-page";

/** OK6: Operatorlar KPI va savdo rejalari (Direktor). */
export default function Page() {
  return (
    <>
      <TopBar titleKey="kpi" />
      <main className="flex-1 overflow-y-auto p-6">
        <KpiPage />
      </main>
    </>
  );
}
