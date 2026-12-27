import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { FlatList, Image, KeyboardAvoidingView, Platform, Pressable, StyleSheet, Text, TextInput, View } from "react-native";
import { router, useFocusEffect, useLocalSearchParams } from "expo-router";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import * as ImagePicker from "expo-image-picker";
import {
  RecordingPresets,
  requestRecordingPermissionsAsync,
  setAudioModeAsync,
  useAudioPlayer,
  useAudioPlayerStatus,
  useAudioRecorder,
} from "expo-audio";
import { ArrowLeft, Camera, CircleCheck, Clock, ImageIcon, Mic, Pause, Play, Send } from "lucide-react-native";
import { useT } from "../../i18n";
import { API_BASE } from "../../lib/api";
import {
  enqueue,
  fileUrl,
  flushChat,
  markRead,
  outboxItems,
  subscribeOutbox,
  taskDone,
  thread,
  type MessageItem,
} from "../../lib/chat";
import { SessionGoneError } from "../../lib/owned-list";
import { MAX_VOICE_MS, formatDuration, pendingFor, voiceFile, type Outgoing } from "../../lib/chat-core";
import { formatDate, formatTime } from "../../lib/format";
import { getMe, getToken } from "../../lib/session";
import { useAsync } from "../../lib/use-async";
import { ErrorState, Loading, Notice } from "../../ui/blocks";
import { color, font, radius, space, text } from "../../ui/theme";
import { threadName } from "../(tabs)/chat";
import { useTheme } from "../../ui/theme-context";
import { ChatThreadV2 } from "../../ui/chat-thread-v2";
import { useUnlocked } from "../../lib/lock";

type Row = { kind: "msg"; m: MessageItem } | { kind: "out"; o: Outgoing };

/**
 * CHT-6: suhbat — xabarlar, rasm (kamera/galereya), ovozli xabar (bosib turib yozish, ≤ 2 daqiqa), topshiriqni «Bajarildi».
 * Internet yoʻq boʻlsa xabar telefonda navbatda turadi («Navbatda») va keyin oʻzi yuboriladi.
 */
/** HV-7: «Yangi imkoniyatlar» yoqilgan boʻlsa — v2 suhbat, aks holda eski ekran oʻzgarishsiz. */
export default function ChatThread() {
  const { newUi } = useTheme();
  return newUi ? <ChatThreadV2 /> : <ChatThreadV1 />;
}

function ChatThreadV1() {
  const { t } = useT();
  const insets = useSafeAreaInsets();
  const { id } = useLocalSearchParams<{ id: string }>();
  const threadId = Number(id);
  const data = useAsync(() => thread(threadId));
  const [myId, setMyId] = useState<number | null>(null);
  const [token, setToken] = useState<string | null>(null);
  const [outbox, setOutbox] = useState<Outgoing[]>([]);
  const [body, setBody] = useState("");
  const [error, setError] = useState<string | null>(null);
  const reload = data.reload;

  useEffect(() => {
    void getMe().then((me) => setMyId(me?.id ?? null));
    void getToken().then(setToken);
    const refresh = () => void outboxItems().then((all) => setOutbox(pendingFor(all, threadId)));
    refresh();
    return subscribeOutbox(refresh);
  }, [threadId]);

  useFocusEffect(
    useCallback(() => {
      const timer = setInterval(() => {
        void flushChat();
        void reload();
      }, 10_000);
      return () => clearInterval(timer);
    }, [reload]),
  );

  const unlocked = useUnlocked();
  const lastId = data.data?.messages.at(-1)?.id;
  const unread = data.data?.thread.unread ?? 0;
  useEffect(() => {
    // Faqat ilova ochiq (PIN oʻtgan) boʻlsa: qulf ostida yuklangan suhbat «oʻqildi» boʻlib qolmasin
    if (unlocked && lastId != null && unread > 0) void markRead(threadId, lastId).catch(() => undefined);
  }, [unlocked, threadId, lastId, unread]);

  const rows = useMemo<Row[]>(() => {
    const msgs: Row[] = (data.data?.messages ?? []).map((m) => ({ kind: "msg", m }));
    const out: Row[] = outbox.map((o) => ({ kind: "out", o }));
    return [...msgs, ...out].reverse();
  }, [data.data, outbox]);

  async function send(text: string | null, file: Outgoing["file"]) {
    setError(null);
    try {
      const rejected = await enqueue(threadId, text, file);
      if (rejected) setError(rejected.problem.detail ?? t("chat.sendFailed"));
    } catch (e) {
      setError(e instanceof SessionGoneError ? t("common.sessionGone") : t("chat.sendFailed"));
    }
    void reload();
  }

  async function pickImage(camera: boolean) {
    const perm = camera ? await ImagePicker.requestCameraPermissionsAsync() : await ImagePicker.requestMediaLibraryPermissionsAsync();
    if (!perm.granted) return setError(t(camera ? "stop.cameraDenied" : "myexp.galleryDenied"));
    const res = camera
      ? await ImagePicker.launchCameraAsync({ mediaTypes: ["images"], quality: 0.6, exif: false })
      : await ImagePicker.launchImageLibraryAsync({ mediaTypes: ["images"], quality: 0.6, exif: false });
    if (res.canceled) return;
    await send(null, { uri: res.assets[0].uri, name: "rasm.jpg", type: "image/jpeg" });
  }

  const th = data.data?.thread;
  const headers = token ? { Authorization: `Bearer ${token}` } : undefined;

  return (
    <KeyboardAvoidingView style={{ flex: 1 }} behavior={Platform.OS === "ios" ? "padding" : undefined}>
      <View style={[styles.header, { paddingTop: insets.top + 12 }]}>
        <Pressable accessibilityRole="button" accessibilityLabel={t("chat.back")} onPress={() => router.back()} hitSlop={10} style={{ padding: 6 }}>
          <ArrowLeft size={24} strokeWidth={1.5} color={color.textPrimary} />
        </Pressable>
        <View style={{ flex: 1 }}>
          <Text style={text.title} numberOfLines={1}>
            {th ? threadName(th, t) : ""}
          </Text>
          {th?.audience === "PERSON" && th.others[0]?.roleName ? <Text style={text.caption}>{th.others[0].roleName}</Text> : null}
        </View>
      </View>
      {data.loading && !data.data ? (
        <Loading />
      ) : data.error && !data.data ? (
        <ErrorState message={t("common.loadError")} retry={() => void reload()} retryLabel={t("common.retry")} />
      ) : (
        <FlatList
          inverted
          data={rows}
          keyExtractor={(r) => (r.kind === "msg" ? `m${r.m.id}` : `o${r.o.id}`)}
          contentContainerStyle={{ padding: space.md, gap: space.sm }}
          renderItem={({ item, index }) =>
            item.kind === "out" ? (
              <Pending o={item.o} />
            ) : (
              <Bubble
                m={item.m}
                mine={item.m.senderId === myId}
                showSender={th?.kind !== "DIRECT" && item.m.senderId !== myId}
                showDay={(() => {
                  const older = rows[index + 1];
                  return !older || older.kind !== "msg" || formatDate(older.m.createdAt) !== formatDate(item.m.createdAt);
                })()}
                myId={myId}
                headers={headers}
                onDone={() => void taskDone(item.m.id).then(reload, () => setError(t("chat.sendFailed")))}
              />
            )
          }
        />
      )}
      <View style={[styles.composer, { paddingBottom: insets.bottom + space.sm }]}>
        {error ? <Notice>{error}</Notice> : null}
        <View style={styles.composerRow}>
          <IconButton label={t("chat.camera")} onPress={() => void pickImage(true)} icon={<Camera size={22} strokeWidth={1.5} color={color.textSecondary} />} />
          <IconButton label={t("chat.gallery")} onPress={() => void pickImage(false)} icon={<ImageIcon size={22} strokeWidth={1.5} color={color.textSecondary} />} />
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
          {body.trim() ? (
            <IconButton
              label={t("chat.send")}
              solid
              onPress={() => {
                const text = body.trim();
                setBody("");
                void send(text, null);
              }}
              icon={<Send size={22} strokeWidth={1.5} color={color.textOnDark} />}
            />
          ) : (
            <VoiceRecorder onRecorded={(uri) => void send(null, voiceFile(uri))} onError={setError} />
          )}
        </View>
      </View>
    </KeyboardAvoidingView>
  );
}

function IconButton({ label, onPress, icon, solid }: { label: string; onPress: () => void; icon: React.ReactNode; solid?: boolean }) {
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      onPress={onPress}
      hitSlop={6}
      style={({ pressed }) => [styles.iconBtn, solid && { backgroundColor: color.primaryButton }, pressed && { opacity: 0.8 }]}
    >
      {icon}
    </Pressable>
  );
}

/** Bosib turib yozish: qoʻyib yuborilsa — yuboriladi; 1 soniyadan qisqa — bekor. 2 daqiqada oʻzi toʻxtaydi. */
function VoiceRecorder({ onRecorded, onError }: { onRecorded: (uri: string) => void; onError: (m: string) => void }) {
  const { t } = useT();
  const recorder = useAudioRecorder({ ...RecordingPresets.LOW_QUALITY, numberOfChannels: 1 });
  const [recording, setRecording] = useState(false);
  const [elapsed, setElapsed] = useState(0);
  const started = useRef(0);

  useEffect(() => {
    if (!recording) return;
    const timer = setInterval(() => {
      const ms = Date.now() - started.current;
      setElapsed(ms);
      if (ms >= MAX_VOICE_MS) void stop();
    }, 250);
    return () => clearInterval(timer);
    // eslint-disable-next-line react-hooks/exhaustive-deps -- stop — shu render
  }, [recording]);

  async function begin() {
    const perm = await requestRecordingPermissionsAsync();
    if (!perm.granted) return onError(t("chat.micDenied"));
    await setAudioModeAsync({ allowsRecording: true, playsInSilentMode: true });
    await recorder.prepareToRecordAsync();
    recorder.record();
    started.current = Date.now();
    setElapsed(0);
    setRecording(true);
  }

  async function stop() {
    if (!recording) return;
    setRecording(false);
    const ms = Date.now() - started.current;
    await recorder.stop();
    await setAudioModeAsync({ allowsRecording: false, playsInSilentMode: true });
    if (ms < 1000 || !recorder.uri) return;
    onRecorded(recorder.uri);
  }

  return (
    <View style={{ flexDirection: "row", alignItems: "center", gap: 6 }}>
      {recording ? <Text style={[text.caption, { color: color.danger }]}>{formatDuration(elapsed)}</Text> : null}
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={t("chat.voiceHold")}
        onPressIn={() => void begin()}
        onPressOut={() => void stop()}
        style={[styles.iconBtn, recording ? { backgroundColor: color.danger } : { backgroundColor: color.primarySoft }]}
      >
        <Mic size={22} strokeWidth={1.5} color={recording ? color.textOnDark : color.primaryButton} />
      </Pressable>
    </View>
  );
}

function Pending({ o }: { o: Outgoing }) {
  const { t } = useT();
  return (
    <View style={[styles.bubble, styles.mine, { opacity: 0.7 }]}>
      <Text style={text.body}>{o.body ?? (o.file?.type.startsWith("audio/") ? t("chat.voice") : t("chat.photo"))}</Text>
      <View style={styles.meta}>
        <Clock size={12} strokeWidth={1.5} color={color.textSecondary} />
        <Text style={text.caption}>{t("chat.queued")}</Text>
      </View>
    </View>
  );
}

function Bubble({
  m,
  mine,
  showSender,
  showDay,
  myId,
  headers,
  onDone,
}: {
  m: MessageItem;
  mine: boolean;
  showSender: boolean;
  showDay: boolean;
  myId: number | null;
  headers: Record<string, string> | undefined;
  onDone: () => void;
}) {
  const { t } = useT();
  const deleted = Boolean(m.deletedAt);
  const my = m.assignees.find((a) => a.employeeId === myId);
  return (
    <View style={{ gap: 4 }}>
      {showDay ? <Text style={[text.caption, { alignSelf: "center" }]}>{formatDate(m.createdAt)}</Text> : null}
      <View style={[styles.bubble, mine ? styles.mine : styles.theirs]}>
        {showSender ? <Text style={[text.caption, { fontFamily: font.semibold }]}>{m.senderName}</Text> : null}
        {m.replyTo ? (
          <View style={styles.quote}>
            <Text style={[text.caption, { fontFamily: font.semibold }]}>{m.replyTo.senderName}</Text>
            <Text style={text.caption} numberOfLines={2}>
              {m.replyTo.deleted ? t("chat.deleted") : m.replyTo.text}
            </Text>
          </View>
        ) : null}
        {deleted ? (
          <Text style={[text.body, { color: color.textSecondary, fontStyle: "italic" }]}>{t("chat.deleted")}</Text>
        ) : (
          <>
            {m.kind === "TASK" ? <Text style={text.bodyStrong}>📋 {m.taskTitle}</Text> : null}
            {m.body ? <Text style={text.body}>{m.body}</Text> : null}
            {m.files.map((f) =>
              f.image ? (
                <Image
                  key={f.id}
                  source={{ uri: fileUrl(API_BASE, f.id), headers }}
                  style={styles.image}
                  accessibilityLabel={f.fileName}
                  resizeMode="cover"
                />
              ) : f.audio ? (
                <VoiceBubble key={f.id} uri={fileUrl(API_BASE, f.id)} headers={headers} />
              ) : (
                <Text key={f.id} style={[text.caption, { color: color.info }]}>
                  📎 {f.fileName}
                </Text>
              ),
            )}
            {my && (my.status === "NEW" || my.status === "IN_PROGRESS") ? (
              <Pressable accessibilityRole="button" onPress={onDone} style={styles.doneBtn}>
                <CircleCheck size={18} strokeWidth={1.5} color={color.success} />
                <Text style={[text.label, { color: color.success }]}>{t("chat.markDone")}</Text>
              </Pressable>
            ) : my?.status === "DONE" ? (
              <Text style={[text.caption, { color: color.success }]}>✓ {t("chat.done")}</Text>
            ) : null}
          </>
        )}
        <Text style={[text.caption, { alignSelf: "flex-end" }]}>{formatTime(m.createdAt)}</Text>
      </View>
    </View>
  );
}

function VoiceBubble({ uri, headers }: { uri: string; headers: Record<string, string> | undefined }) {
  const { t } = useT();
  const player = useAudioPlayer({ uri, headers });
  const status = useAudioPlayerStatus(player);
  const playing = status.playing;
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={playing ? t("chat.pause") : t("chat.play")}
      onPress={() => {
        if (playing) player.pause();
        else {
          if (status.didJustFinish || (status.duration > 0 && status.currentTime >= status.duration)) void player.seekTo(0);
          player.play();
        }
      }}
      style={styles.voice}
    >
      {playing ? <Pause size={20} strokeWidth={1.5} color={color.primaryButton} /> : <Play size={20} strokeWidth={1.5} color={color.primaryButton} />}
      <Text style={text.caption}>
        {formatDuration(status.currentTime * 1000)} / {formatDuration((status.duration || 0) * 1000)}
      </Text>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  header: { flexDirection: "row", alignItems: "center", gap: space.sm, backgroundColor: color.surface, borderBottomWidth: 1, borderBottomColor: color.border, paddingHorizontal: space.md, paddingBottom: space.md },
  bubble: { maxWidth: "85%", borderRadius: radius.card, padding: space.md, gap: 6, borderWidth: 1 },
  mine: { alignSelf: "flex-end", backgroundColor: color.primarySoft, borderColor: color.primarySoft },
  theirs: { alignSelf: "flex-start", backgroundColor: color.surface, borderColor: color.border },
  meta: { flexDirection: "row", alignItems: "center", gap: 4, alignSelf: "flex-end" },
  quote: { borderLeftWidth: 2, borderLeftColor: color.primary, paddingLeft: space.sm },
  image: { width: 220, height: 160, borderRadius: radius.control, backgroundColor: color.background },
  voice: { flexDirection: "row", alignItems: "center", gap: space.sm, minHeight: 44, paddingHorizontal: space.sm, borderRadius: radius.control, backgroundColor: color.surface },
  doneBtn: { flexDirection: "row", alignItems: "center", gap: 6, minHeight: 44, borderWidth: 1, borderColor: color.successBorder, backgroundColor: color.successBg, borderRadius: radius.control, paddingHorizontal: space.md, alignSelf: "flex-start" },
  composer: { gap: space.sm, paddingHorizontal: space.sm, paddingTop: space.sm, backgroundColor: color.surface, borderTopWidth: 1, borderTopColor: color.border },
  composerRow: { flexDirection: "row", alignItems: "flex-end", gap: 6 },
  iconBtn: { width: 44, height: 44, borderRadius: 22, alignItems: "center", justifyContent: "center" },
  input: { flex: 1, minHeight: 44, maxHeight: 120, borderWidth: 1, borderColor: color.border, borderRadius: radius.control, paddingHorizontal: space.md, paddingVertical: 10, fontSize: 15, color: color.textPrimary },
});
