import type { Metadata } from "next";
import { notFound } from "next/navigation";
import { isTemplateCode } from "@/features/platform/message-codes";
import { TemplateEditorScreen } from "./template-editor-screen";

export const metadata: Metadata = { title: "Shablon — 100+ Platforma", robots: { index: false, follow: false } };

export default async function PlatformTemplatePage({ params }: { params: Promise<{ code: string }> }) {
  const { code } = await params;
  if (!isTemplateCode(code)) notFound();
  return <TemplateEditorScreen key={code} code={code} />;
}
