import type { Metadata } from "next";
import { ResetScreen } from "./reset-screen";

export const metadata: Metadata = {
  title: "Yangi parol — 100+ Platforma",
  robots: { index: false, follow: false },
  referrer: "no-referrer",
};

export default async function PlatformResetPage({ params }: { params: Promise<{ token: string }> }) {
  const { token } = await params;
  return <ResetScreen token={token} />;
}
