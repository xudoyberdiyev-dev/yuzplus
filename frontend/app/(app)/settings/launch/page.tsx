import { TopBar } from "@/components/shell/topbar";
import { LaunchPage } from "@/features/settings/launch-page";

export default function Page() {
  return (
    <>
      <TopBar titleKey="launch" />
      <main className="flex-1 overflow-y-auto p-4 md:p-6">
        <LaunchPage />
      </main>
    </>
  );
}
