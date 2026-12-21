// «Yangi imkoniyatlar» kaliti (SA0-1: MeResponse.features). Kalit oʻchiq — hozirgi ilova oʻzgarishsiz.
export const NEW_FEATURES = "new_features";

/** Haydovchi ilovasining v2 koʻrinishi yoqilganmi (HV). */
export function hasNewUi(me: { features?: readonly string[] | null } | null | undefined): boolean {
  return !!me?.features?.includes(NEW_FEATURES);
}
