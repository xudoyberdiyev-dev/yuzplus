import type { Metadata } from "next";
import { InviteScreen } from "./invite-screen";

export const metadata: Metadata = { title: "Taklif — 100+ Platforma", robots: { index: false, follow: false }, referrer: "no-referrer" };

export default async function PlatformInvitePage({ params }: { params: Promise<{ token: string }> }) {
  const { token } = await params;
  return <InviteScreen token={token} />;
}
