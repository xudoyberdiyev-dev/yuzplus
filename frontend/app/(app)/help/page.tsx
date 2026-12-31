import { Suspense } from "react";
import { TopBar } from "@/components/shell/topbar";
import { HelpdeskPage } from "@/features/helpdesk/helpdesk-page";

export default function Page() {
  return (
    <>
      <TopBar titleKey="help" />
      <main className="flex-1 overflow-y-auto p-6">
        <Suspense>
          <HelpdeskPage />
        </Suspense>
      </main>
    </>
  );
}
