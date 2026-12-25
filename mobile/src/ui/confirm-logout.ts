import { Alert } from "react-native";
import { unsentCount } from "../lib/auth";

/**
 * Chiqishdan oldin: telefonda yuborilmagan amal yoki xabar boʻlsa — ogohlantirish va tasdiq (chiqishda ular oʻchiriladi).
 * Boʻlmasa — darhol {@code go}.
 */
export async function confirmLogout(
  text: { title: string; body: (count: number) => string; confirm: string; cancel: string },
  go: () => void,
  cancel: () => void,
): Promise<void> {
  const n = await unsentCount();
  if (n === 0) return go();
  Alert.alert(text.title, text.body(n), [
    { text: text.cancel, style: "cancel", onPress: cancel },
    { text: text.confirm, style: "destructive", onPress: go },
  ], { cancelable: true, onDismiss: cancel });
}
