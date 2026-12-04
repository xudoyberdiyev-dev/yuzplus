import { TopBar } from "@/components/shell/topbar";
import { PlanFactPage } from "@/features/reports/director/plan-fact";

export default function Page() {
  return (
    <>
      <TopBar titleKey="reportsPlanFact" />
      <main className="flex-1 overflow-y-auto p-4 md:p-6">
        <PlanFactPage />
      </main>
    </>
  );
}
