import { Suspense } from "react";
import { TopBar } from "@/components/shell/topbar";
import { AssistantQuestionsPage } from "@/features/assistant/questions-page";

/** Sozlamalar → «Xodimlar savollari» (YAI 2-qism): AI yordamchiga berilgan savollar — egasi/Direktor uchun. */
export default function Page() {
  return (
    <>
      <TopBar titleKey="settingsAssistant" />
      <main className="flex-1 overflow-y-auto p-4 md:p-6">
        <Suspense>
          <AssistantQuestionsPage />
        </Suspense>
      </main>
    </>
  );
}
