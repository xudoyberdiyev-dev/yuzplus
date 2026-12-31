import { OfflineBanner } from "@/components/shell/offline-banner";
import { RouteGuard } from "@/components/shell/route-guard";
import { Sidebar } from "@/components/shell/sidebar";
import { Telemetry } from "@/components/shell/telemetry";
import { HelpWidget } from "@/features/assistant/help-widget";
import { AuthGate } from "@/features/auth/auth-gate";
import { ThemeSync } from "@/features/profile/theme-sync";
import { SupportSessionBanner } from "@/features/support-access/support-session-banner";
import { TermIntl } from "@/features/term/term-intl";

export default function AppLayout({ children }: LayoutProps<"/">) {
  return (
    <AuthGate>
      <TermIntl>
        <div className="relative flex h-dvh overflow-hidden print:block print:h-auto print:overflow-visible">
          <ThemeSync />
          <Telemetry />
          <Sidebar />
          <div data-app-content className="flex min-w-0 flex-1 flex-col">
            <SupportSessionBanner />
            <OfflineBanner />
            <RouteGuard>{children}</RouteGuard>
          </div>
          <HelpWidget />
        </div>
      </TermIntl>
    </AuthGate>
  );
}
