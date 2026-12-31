import { Suspense } from "react";
import { TopBar } from "@/components/shell/topbar";
import { TemperaturePage } from "@/features/temperature/temperature-page";

export default function Page() {
  return (
    <>
      <TopBar titleKey="temperature" />
      <main className="flex-1 overflow-y-auto p-6">
        <Suspense>
          <TemperaturePage />
        </Suspense>
      </main>
    </>
  );
}
