// Chiqish tartibi (sof qism, testlanadi): mahalliy navbat faqat aniq chiqishda (tasdiq bilan) oʻchiriladi.

export type LogoutSteps = {
  unregisterPush: () => Promise<void>;
  /** Server tokenni bekor qiladi (xato — eʼtiborsiz: tarmoq yoʻq yoki token allaqachon yaroqsiz). */
  revoke: () => Promise<unknown>;
  clearSession: () => Promise<void>;
  clearPin: () => Promise<void>;
  wipeLocal: () => Promise<void>;
};

export type LogoutOptions = {
  /**
   * true — faqat «Chiqish» tugmasidan tasdiq bilan: yuborilmagan navbat va chat telefondan oʻchiriladi.
   * Aks holda (PIN bloklandi, «PIN-ni unutdim») navbat saqlanadi — u xodimga bogʻlangan va oʻsha xodim
   * qayta kirganda yuboriladi; boshqa odam PIN’ni ataylab xato terib uni yoʻq qila olmaydi.
   */
  wipe?: boolean;
};

export async function runLogout(steps: LogoutSteps, opts: LogoutOptions = {}): Promise<void> {
  await steps.unregisterPush();
  try {
    await steps.revoke();
  } catch {
    // baribir mahalliy sessiya tozalanadi
  }
  await steps.clearSession();
  await steps.clearPin();
  if (opts.wipe === true) await steps.wipeLocal();
}
