import { useCallback, useState, type ReactNode } from "react";
import { ActivityIndicator, FlatList, KeyboardAvoidingView, Platform, Pressable, RefreshControl, StyleSheet, Text, TextInput, View } from "react-native";
import { router, useFocusEffect } from "expo-router";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { CircleAlert, MessageCirclePlus, MessagesSquare, Paperclip, Send } from "lucide-react-native";
import { useT } from "../i18n";
import { ApiError } from "../lib/api";
import { recipients, start, threads, type Person, type ThreadSummary } from "../lib/chat";
import { initials, listTime, threadName, unreadBadge } from "../lib/chat-view";
import { useAsync } from "../lib/use-async";
import { font } from "./theme";
import { useTheme } from "./theme-context";
import { Btn, Card, Header, v2text } from "./v2";

// HV-7 (4-qism): «Chat» v2 — suhbatlar roʻyxati va yangi xabar (dizayn: 12 Chat). Mantiq eski ekranlar bilan aynan bir xil:
// roʻyxat — ekran ochilganda + har 15 soniyada yangilanadi; yangi xabar — start() → suhbatga oʻtish.

/** Suhbatlar roʻyxati (pastki menyu «Chat»). */
export function ChatListV2() {
  const { t } = useT();
  const { p } = useTheme();
  const list = useAsync(threads);
  const reload = list.reload;
  useFocusEffect(
    useCallback(() => {
      void reload();
      const timer = setInterval(() => void reload(), 15_000);
      return () => clearInterval(timer);
    }, [reload]),
  );
  const items = list.data?.items ?? [];
  return (
    <View style={{ flex: 1, backgroundColor: p.bg }}>
      <Header title={t("chat.title")} />
      {/* Har qanday holatda (yuklanish, xato, boʻsh) ham koʻrinadi */}
      <View style={st.top}>
        <Btn label={t("chat.new")} icon={MessageCirclePlus} onPress={() => router.push("/chat/new")} />
      </View>
      {list.loading && !list.data ? (
        <View style={st.center}>
          <ActivityIndicator color={p.accent} accessibilityLabel={t("hv.chat.loading")} />
        </View>
      ) : list.error && !list.data ? (
        <View style={[st.body, { paddingTop: 0 }]}>
          <LoadError retry={() => void reload()} />
        </View>
      ) : (
        <FlatList
          data={items}
          keyExtractor={(th) => String(th.id)}
          contentContainerStyle={[st.body, { paddingTop: 0 }]}
          refreshControl={<RefreshControl refreshing={list.loading} onRefresh={() => void reload()} tintColor={p.accent} />}
          ListEmptyComponent={
            <View style={st.empty}>
              <MessagesSquare size={40} strokeWidth={1.5} color={p.text2} />
              <Text style={[v2text.strong, { color: p.text }]}>{t("chat.emptyTitle")}</Text>
              <Text style={[v2text.lab, { color: p.text2, textAlign: "center" }]}>{t("chat.emptyHint")}</Text>
            </View>
          }
          renderItem={({ item }) => <ThreadRow th={item} onPress={() => router.push(`/chat/${item.id}`)} />}
        />
      )}
    </View>
  );
}

/** Dumaloq avatar — ism harflari. */
export function Avatar({ name, size = 44 }: { name: string; size?: number }) {
  const { p } = useTheme();
  return (
    <View style={[st.avatar, { width: size, height: size, borderRadius: size / 2, backgroundColor: p.soft }]} importantForAccessibility="no-hide-descendants">
      <Text style={[st.avatarText, { color: p.softText, fontSize: size > 40 ? 16 : 14 }]}>{initials(name)}</Text>
    </View>
  );
}

/** Yuklash xatosi: nima boʻldi + qayta urinish. */
export function LoadError({ retry }: { retry: () => void }) {
  const { t } = useT();
  const { p } = useTheme();
  return (
    <Card style={{ gap: 10 }}>
      <Text style={[v2text.body, { color: p.text }]}>{t("common.loadError")}</Text>
      <Btn label={t("common.retry")} variant="secondary" onPress={retry} />
    </Card>
  );
}

/** Xato xabari (yuborilmadi va h.k.): ikonka + matn, xavf rangida. */
export function ErrorNote({ children }: { children: ReactNode }) {
  const { p } = useTheme();
  return (
    <View style={[st.note, { backgroundColor: p.dangerBg }]} accessibilityRole="alert">
      <CircleAlert size={18} strokeWidth={1.5} color={p.danger} />
      <Text style={[v2text.lab, { color: p.danger, flex: 1 }]}>{children}</Text>
    </View>
  );
}

function ThreadRow({ th, onPress }: { th: ThreadSummary; onPress: () => void }) {
  const { t } = useT();
  const { p } = useTheme();
  const name = threadName(th, t);
  const badge = unreadBadge(th.unread);
  const sender = th.kind !== "DIRECT" && th.lastSenderName ? `${th.lastSenderName}: ` : "";
  // Ekran oʻquvchi uchun bitta yorliq: nom, oxirgi xabar, oʻqilmaganlar soni
  const a11y = [name, `${sender}${th.lastText ?? t("hv.chat.file")}`, listTime(th.lastMessageAt), th.unread > 0 ? t("chat.unread", { n: th.unread }) : null]
    .filter(Boolean)
    .join(", ");
  return (
    <Pressable accessibilityRole="button" accessibilityLabel={a11y} onPress={onPress} style={({ pressed }) => [pressed && { opacity: 0.7 }]}>
      <Card style={st.row}>
        <Avatar name={name} />
        <View style={{ flex: 1, gap: 2 }}>
          <View style={st.line}>
            <Text style={[th.unread > 0 ? v2text.strong : v2text.body, { color: p.text, flex: 1 }]} numberOfLines={1}>
              {name}
            </Text>
            <Text style={[v2text.lab, { color: badge ? p.softText : p.text2 }]}>{listTime(th.lastMessageAt)}</Text>
          </View>
          <View style={st.line}>
            {th.lastText != null ? (
              <Text style={[v2text.lab, { flex: 1, color: th.unread > 0 ? p.text : p.text2 }]} numberOfLines={1}>
                {sender}
                {th.lastText}
              </Text>
            ) : (
              <View style={[st.line, { flex: 1, gap: 4 }]}>
                <Text style={[v2text.lab, { color: th.unread > 0 ? p.text : p.text2 }]} numberOfLines={1}>
                  {sender}
                </Text>
                <Paperclip size={13} strokeWidth={1.5} color={p.text2} />
                <Text style={[v2text.lab, { color: th.unread > 0 ? p.text : p.text2, flexShrink: 1 }]} numberOfLines={1}>
                  {t("hv.chat.file")}
                </Text>
              </View>
            )}
            {badge ? (
              <View style={[st.badge, { backgroundColor: p.primary }]} accessibilityLabel={t("chat.unread", { n: th.unread })}>
                <Text style={[st.badgeText, { color: p.onPrimary }]}>{badge}</Text>
              </View>
            ) : null}
          </View>
        </View>
      </Card>
    </Pressable>
  );
}

/** Yangi xabar: oʻz filialidagi Ombor mudiri, Operator yoki Filial rahbarini tanlash va birinchi xabar. */
export function NewChatV2() {
  const { t } = useT();
  const { p } = useTheme();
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
    <KeyboardAvoidingView style={{ flex: 1, backgroundColor: p.bg }} behavior={Platform.OS === "ios" ? "padding" : undefined}>
      <Header title={t("chat.new")} back />
      {people.loading && !people.data ? (
        <View style={st.center}>
          <ActivityIndicator color={p.accent} accessibilityLabel={t("hv.chat.loading")} />
        </View>
      ) : people.error ? (
        <View style={[st.body, { flex: 1 }]}>
          <LoadError retry={() => void people.reload()} />
        </View>
      ) : (
        <FlatList
          data={people.data ?? []}
          keyExtractor={(x) => String(x.id)}
          contentContainerStyle={st.body}
          keyboardShouldPersistTaps="handled"
          ListHeaderComponent={<Text style={[v2text.section, { color: p.text2 }]}>{t("chat.whoHint")}</Text>}
          ListEmptyComponent={
            <Card>
              <Text style={[v2text.body, { color: p.text2 }]}>{t("chat.noRecipients")}</Text>
            </Card>
          }
          renderItem={({ item }) => {
            const on = picked?.id === item.id;
            return (
              <Pressable accessibilityRole="radio" accessibilityState={{ selected: on, checked: on }} onPress={() => setPicked(item)}>
                <Card highlight={on} style={[st.row, on && { backgroundColor: p.soft }]}>
                  <Avatar name={item.fullName} size={40} />
                  <View style={{ flex: 1, gap: 2 }}>
                    <Text style={[v2text.strong, { color: p.text }]}>{item.fullName}</Text>
                    <Text style={[v2text.lab, { color: p.text2 }]}>{[item.roleName, item.branchName].filter(Boolean).join(" · ")}</Text>
                  </View>
                </Card>
              </Pressable>
            );
          }}
        />
      )}
      <View style={[st.composer, { backgroundColor: p.card, borderTopColor: p.line, paddingBottom: insets.bottom + 10 }]}>
        {error ? <ErrorNote>{error}</ErrorNote> : null}
        <TextInput
          value={body}
          onChangeText={setBody}
          placeholder={t("chat.placeholder")}
          placeholderTextColor={p.text2}
          multiline
          maxLength={4000}
          style={[st.input, { borderColor: p.line, backgroundColor: p.card, color: p.text }]}
          accessibilityLabel={t("chat.placeholder")}
        />
        <Btn label={t("chat.send")} icon={Send} loading={busy} disabled={!picked || !body.trim()} onPress={() => void submit()} />
      </View>
    </KeyboardAvoidingView>
  );
}

const st = StyleSheet.create({
  body: { padding: 16, gap: 8, paddingBottom: 24 },
  top: { paddingHorizontal: 16, paddingTop: 12, paddingBottom: 8 },
  center: { flex: 1, paddingVertical: 32, alignItems: "center" },
  empty: { alignItems: "center", gap: 8, padding: 32, marginTop: 24 },
  row: { flexDirection: "row", alignItems: "center", gap: 12, minHeight: 64 },
  line: { flexDirection: "row", alignItems: "center", gap: 8 },
  avatar: { alignItems: "center", justifyContent: "center" },
  avatarText: { fontFamily: font.semibold },
  badge: { minWidth: 22, height: 22, borderRadius: 11, alignItems: "center", justifyContent: "center", paddingHorizontal: 6 },
  badgeText: { fontFamily: font.semibold, fontSize: 12 },
  note: { flexDirection: "row", alignItems: "center", gap: 8, borderRadius: 12, paddingHorizontal: 12, paddingVertical: 10 },
  composer: { gap: 8, paddingHorizontal: 12, paddingTop: 10, borderTopWidth: 1 },
  input: { minHeight: 52, maxHeight: 120, borderWidth: 1, borderRadius: 12, paddingHorizontal: 14, paddingVertical: 14, fontSize: 16, fontFamily: font.regular },
});
