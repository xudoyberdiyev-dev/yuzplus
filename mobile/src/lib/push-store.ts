import { File, Paths } from "expo-file-system";

// Push tokeni (qurilmada): kirganda yoziladi, chiqishda va sessiya tugaganda tozalanadi.
export const PUSH_FILE = "push-token.json";

/** Mahalliy push tokenini tozalash (serverga soʻrovsiz). Hech qachon xato tashlamaydi. */
export async function clearPushToken(): Promise<void> {
  try {
    await new File(Paths.document, PUSH_FILE).write("{}");
  } catch {
    // fayl yoʻq
  }
}
