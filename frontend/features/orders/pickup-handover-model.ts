// OLIB-RASM: «Mijozga topshirish» oynasining sof mantiqi (testlanadi).

/** Server bilan bir xil: koʻpi bilan 3 ta topshirish rasmi. */
export const HANDOVER_MAX_PHOTOS = 3;

export interface HandoverDraft {
  photos: number;
  receiver: string;
}

/** «Topshirish» tugmasi faol boʻlishi uchun: kamida 1 rasm va «Kim olib ketdi» (boʻsh joylarsiz). */
export function handoverMissing(d: HandoverDraft): Array<"photo" | "receiver"> {
  const out: Array<"photo" | "receiver"> = [];
  if (d.photos < 1) out.push("photo");
  if (!d.receiver.trim()) out.push("receiver");
  return out;
}
