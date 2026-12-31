import { TopBar } from "@/components/shell/topbar";
import { MigrationWizard } from "@/features/migration/migration-wizard";

export default function Page() {
  return (
    <>
      <TopBar titleKey="settingsMigration" />
      <main className="flex-1 overflow-y-auto p-6">
        <MigrationWizard />
      </main>
    </>
  );
}
