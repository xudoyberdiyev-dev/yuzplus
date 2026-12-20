import { useCallback } from "react";
import { FlatList, Pressable, RefreshControl, StyleSheet, Text, View } from "react-native";
import { router, useFocusEffect } from "expo-router";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { MessageCirclePlus, MessagesSquare } from "lucide-react-native";
import { useT } from "../../i18n";
import { threads, type ThreadSummary } from "../../lib/chat";
import { formatDate, formatTime } from "../../lib/format";
import { useAsync } from "../../lib/use-async";
import { ErrorState, Loading } from "../../ui/blocks";
import { color, font, radius, space, text } from "../../ui/theme";
import { useTheme } from "../../ui/theme-context";
import { ChatListV2 } from "../../ui/chat-v2";
import { threadName } from "../../lib/chat-view";

// HV-7: nom funksiyasi sof modulga koʻchdi (v2 ham ishlatadi); eski import yoʻli saqlanadi
export { threadName };

/** CHT-6: «Chat» — suhbatlar roʻyxati (oxirgi xabar boʻyicha), oʻqilmaganlar soni, yangi xabar. */
/** HV-7: «Yangi imkoniyatlar» yoqilgan boʻlsa — v2 roʻyxat, aks holda eski ekran oʻzgarishsiz. */
export default function Chat() {
  const { newUi } = useTheme();
  return newUi ? <ChatListV2 /> : <ChatV1 />;
}

function ChatV1() {
  const { t } = useT();
  const insets = useSafeAreaInsets();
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
    <View style={{ flex: 1 }}>
      <View style={[styles.header, { paddingTop: insets.top + 20 }]}>
        <Text style={[text.title, { flex: 1 }]}>{t("chat.title")}</Text>
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={t("chat.new")}
          onPress={() => router.push("/chat/new")}
          hitSlop={10}
          style={styles.newBtn}
        >
          <MessageCirclePlus size={22} strokeWidth={1.5} color={color.textOnDark} />
          <Text style={styles.newText}>{t("chat.new")}</Text>
        </Pressable>
      </View>
      {list.loading && !list.data ? (
        <Loading />
      ) : list.error && !list.data ? (
        <ErrorState message={t("common.loadError")} retry={() => void reload()} retryLabel={t("common.retry")} />
      ) : (
        <FlatList
          data={items}
          keyExtractor={(th) => String(th.id)}
          refreshControl={<RefreshControl refreshing={list.loading} onRefresh={() => void reload()} />}
          ListEmptyComponent={
            <View style={styles.empty}>
              <MessagesSquare size={40} strokeWidth={1.5} color={color.textDisabled} />
              <Text style={text.bodyStrong}>{t("chat.emptyTitle")}</Text>
              <Text style={[text.caption, { textAlign: "center" }]}>{t("chat.emptyHint")}</Text>
            </View>
          }
          renderItem={({ item }) => <Row th={item} onPress={() => router.push(`/chat/${item.id}`)} />}
        />
      )}
    </View>
  );
}

function when(iso: string): string {
  const d = new Date(iso);
  return formatDate(d) === formatDate(new Date()) ? formatTime(d) : formatDate(d).slice(0, 5);
}

function Row({ th, onPress }: { th: ThreadSummary; onPress: () => void }) {
  const { t } = useT();
  const name = threadName(th, t);
  const preview = th.lastText ?? t("chat.attachment");
  return (
    <Pressable accessibilityRole="button" onPress={onPress} style={({ pressed }) => [styles.row, pressed && { backgroundColor: color.background }]}>
      <View style={styles.avatar}>
        <Text style={styles.avatarText}>{name.slice(0, 1).toUpperCase()}</Text>
      </View>
      <View style={{ flex: 1, gap: 2 }}>
        <View style={styles.line}>
          <Text style={[th.unread > 0 ? text.bodyStrong : text.body, { flex: 1 }]} numberOfLines={1}>
            {name}
          </Text>
          <Text style={text.caption}>{when(th.lastMessageAt)}</Text>
        </View>
        <View style={styles.line}>
          <Text style={[text.caption, { flex: 1, color: th.unread > 0 ? color.textPrimary : color.textSecondary }]} numberOfLines={1}>
            {th.kind !== "DIRECT" && th.lastSenderName ? `${th.lastSenderName}: ` : ""}
            {preview}
          </Text>
          {th.unread > 0 ? (
            <View style={styles.badge} accessibilityLabel={t("chat.unread", { n: th.unread })}>
              <Text style={styles.badgeText}>{th.unread > 99 ? "99+" : th.unread}</Text>
            </View>
          ) : null}
        </View>
      </View>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  header: {
    backgroundColor: color.surface,
    borderBottomWidth: 1,
    borderBottomColor: color.border,
    paddingHorizontal: 20,
    paddingBottom: 14,
    flexDirection: "row",
    alignItems: "center",
    gap: space.sm,
  },
  newBtn: {
    flexDirection: "row",
    alignItems: "center",
    gap: 6,
    backgroundColor: color.primaryButton,
    borderRadius: radius.control,
    paddingHorizontal: 12,
    minHeight: 44,
  },
  newText: { fontFamily: font.semibold, fontSize: 14, color: color.textOnDark },
  row: { flexDirection: "row", alignItems: "center", gap: space.md, paddingHorizontal: space.lg, paddingVertical: space.md, backgroundColor: color.surface, borderBottomWidth: 1, borderBottomColor: color.divider },
  avatar: { width: 44, height: 44, borderRadius: 22, backgroundColor: color.primarySoft, alignItems: "center", justifyContent: "center" },
  avatarText: { fontFamily: font.semibold, fontSize: 17, color: color.primaryButton },
  line: { flexDirection: "row", alignItems: "center", gap: space.sm },
  badge: { minWidth: 22, height: 22, borderRadius: 11, backgroundColor: color.primaryButton, alignItems: "center", justifyContent: "center", paddingHorizontal: 6 },
  badgeText: { fontFamily: font.semibold, fontSize: 12, color: color.textOnDark },
  empty: { alignItems: "center", gap: space.sm, padding: space.xxl, marginTop: 40 },
});
