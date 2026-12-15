import { Suspense } from "react";
import { TopBar } from "@/components/shell/topbar";
import { PanelMonitorPage } from "@/features/panel-monitor/panel-monitor";

export default function Page() {
  return (
    <>
      <TopBar titleKey="panelMonitor" />
      <main className="flex-1 overflow-y-auto p-4 md:p-6">
        <Suspense>
          <PanelMonitorPage />
        </Suspense>
      </main>
    </>
  );
}
