import { TopBar } from "@/components/shell/topbar";
import { IntegrationsPage } from "@/features/integrations/integrations-page";

export default function Page() {
  return (
    <>
      <TopBar titleKey="settingsIntegrations" />
      <main className="flex-1 overflow-y-auto p-6">
        <IntegrationsPage />
      </main>
    </>
  );
}
