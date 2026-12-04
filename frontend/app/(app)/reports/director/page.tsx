import { TopBar } from "@/components/shell/topbar";
import { DirectorMainPage } from "@/features/reports/director/director-main";

export default function Page() {
  return (
    <>
      <TopBar titleKey="directorAnalytics" />
      <main className="flex-1 overflow-y-auto p-4 md:p-6">
        <DirectorMainPage />
      </main>
    </>
  );
}
