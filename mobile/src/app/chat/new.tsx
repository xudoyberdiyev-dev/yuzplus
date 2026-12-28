import { useState } from "react";
import { FlatList, KeyboardAvoidingView, Platform, Pressable, StyleSheet, Text, TextInput, View } from "react-native";
import { router } from "expo-router";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { ArrowLeft, Send } from "lucide-react-native";
import { useT } from "../../i18n";
import { ApiError } from "../../lib/api";
import { recipients, start, type Person } from "../../lib/chat";
import { useAsync } from "../../lib/use-async";
import { ErrorState, Loading, Notice } from "../../ui/blocks";
import { Button } from "../../ui/parts";
import { color, radius, space, text } from "../../ui/theme";
import { useTheme } from "../../ui/theme-context";
import { NewChatV2 } from "../../ui/chat-v2";

/** CHT-6: yangi xabar — haydovchi oʻz filialidagi Ombor mudiri, Operator yoki Filial rahbarini tanlaydi. */
/** HV-7: «Yangi imkoniyatlar» yoqilgan boʻlsa — v2 koʻrinish, aks holda eski ekran oʻzgarishsiz. */
export default function NewChat() {
  const { newUi } = useTheme();
  return newUi ? <NewChatV2 /> : <NewChatV1 />;
}

function NewChatV1() {
  const { t } = useT();
  const insets = useSafeAreaInsets();
  const people = useAsync(recipients);
  const [picked, setPicked] = useState<Person | null>(null);
  const [body, setBody] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function submit() {
    if (!picked || !body.trim()) return;
    setBusy(true);
    setError(null);
    try {
      const r = await start(picked.id, body.trim());
      router.replace(`/chat/${r.threadId}`);
    } catch (e) {
      setError(e instanceof ApiError && e.problem.detail ? e.problem.detail : t("chat.sendFailed"));
    } finally {
      setBusy(false);
    }
  }

  return (
    <KeyboardAvoidingView style={{ flex: 1 }} behavior={Platform.OS === "ios" ? "padding" : undefined}>
      <View style={[styles.header, { paddingTop: insets.top + 12 }]}>
        <Pressable accessibilityRole="button" accessibilityLabel={t("chat.back")} onPress={() => router.back()} hitSlop={10} style={{ padding: 6 }}>
          <ArrowLeft size={24} strokeWidth={1.5} color={color.textPrimary} />
        </Pressable>
        <Text style={text.title}>{t("chat.new")}</Text>
      </View>
      {people.loading && !people.data ? (
        <Loading />
      ) : people.error ? (
        <ErrorState message={t("common.loadError")} retry={() => void people.reload()} retryLabel={t("common.retry")} />
      ) : (
        <FlatList
          data={people.data ?? []}
          keyExtractor={(p) => String(p.id)}
          contentContainerStyle={{ padding: space.lg, gap: space.sm }}
          ListHeaderComponent={<Text style={[text.caption, { marginBottom: space.sm }]}>{t("chat.whoHint")}</Text>}
          ListEmptyComponent={<Notice tone="info">{t("chat.noRecipients")}</Notice>}
          renderItem={({ item }) => {
            const on = picked?.id === item.id;
            return (
              <Pressable
                accessibilityRole="radio"
                accessibilityState={{ selected: on }}
                onPress={() => setPicked(item)}
                style={[styles.person, on && { borderColor: color.primary, backgroundColor: color.primarySoft }]}
              >
                <Text style={text.bodyStrong}>{item.fullName}</Text>
                <Text style={text.caption}>{[item.roleName, item.branchName].filter(Boolean).join(" · ")}</Text>
              </Pressable>
            );
          }}
        />
      )}
      <View style={[styles.composer, { paddingBottom: insets.bottom + space.md }]}>
        {error ? <Notice>{error}</Notice> : null}
        <TextInput
          value={body}
          onChangeText={setBody}
          placeholder={t("chat.placeholder")}
          placeholderTextColor={color.textDisabled}
          multiline
          maxLength={4000}
          style={styles.input}
          accessibilityLabel={t("chat.placeholder")}
        />
        <Button label={t("chat.send")} icon={Send} loading={busy} disabled={!picked || !body.trim()} onPress={() => void submit()} />
      </View>
    </KeyboardAvoidingView>
  );
}

const styles = StyleSheet.create({
  header: { flexDirection: "row", alignItems: "center", gap: space.sm, backgroundColor: color.surface, borderBottomWidth: 1, borderBottomColor: color.border, paddingHorizontal: space.md, paddingBottom: space.md },
  person: { borderWidth: 1, borderColor: color.border, borderRadius: radius.card, padding: space.md, backgroundColor: color.surface, gap: 2, minHeight: 56 },
  composer: { gap: space.sm, padding: space.md, backgroundColor: color.surface, borderTopWidth: 1, borderTopColor: color.border },
  input: { minHeight: 48, maxHeight: 120, borderWidth: 1, borderColor: color.border, borderRadius: radius.control, paddingHorizontal: space.md, paddingVertical: 10, fontSize: 15, color: color.textPrimary },
});
