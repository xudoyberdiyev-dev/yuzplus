import * as Crypto from "expo-crypto";
import * as SecureStore from "expo-secure-store";
import { makeCheckPin, pinMaterial } from "./pin";

const K = { hash: "yuzplus.pin.hash", salt: "yuzplus.pin.salt", failed: "yuzplus.pin.failed" } as const;

async function digest(pin: string, salt: string): Promise<string> {
  return Crypto.digestStringAsync(Crypto.CryptoDigestAlgorithm.SHA256, pinMaterial(pin, salt));
}

export async function hasPin(): Promise<boolean> {
  return (await SecureStore.getItemAsync(K.hash)) !== null;
}

export async function savePin(pin: string): Promise<void> {
  const salt = Crypto.randomUUID();
  await SecureStore.setItemAsync(K.salt, salt);
  await SecureStore.setItemAsync(K.hash, await digest(pin, salt));
  await SecureStore.setItemAsync(K.failed, "0");
}

export type { PinCheck } from "./pin";

/** Modul darajasida bitta zanjir: ikki ekran/bosish bir vaqtda chaqirsa ham tekshiruvlar navbat bilan. */
export const checkPin = makeCheckPin({
  read: async () => {
    const [hash, salt, failed] = await Promise.all([
      SecureStore.getItemAsync(K.hash),
      SecureStore.getItemAsync(K.salt),
      SecureStore.getItemAsync(K.failed),
    ]);
    return { hash, salt, failed };
  },
  setFailed: (failed) => SecureStore.setItemAsync(K.failed, String(failed)),
  digest,
  clear: () => clearPin(),
});

/** HV-8: barmoq izi bilan muvaffaqiyatli kirish — toʻgʻri PIN kabi xato urinishlar hisoblagichi nolga tushadi. */
export async function resetPinFailures(): Promise<void> {
  await SecureStore.setItemAsync(K.failed, "0");
}

/** HV-8: barmoq izi bilan muvaffaqiyatli kirish — toʻgʻri PIN kabi xato urinishlar hisoblagichi nolga tushadi. */
export async function resetPinFailures(): Promise<void> {
  await SecureStore.setItemAsync(K.failed, "0");
}

export async function clearPin(): Promise<void> {
  await Promise.all(Object.values(K).map((k) => SecureStore.deleteItemAsync(k)));
}
