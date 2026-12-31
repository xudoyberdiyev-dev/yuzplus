import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { ActivityIndicator, FlatList, Image, KeyboardAvoidingView, Platform, Pressable, StyleSheet, Text, TextInput, View } from "react-native";
import { useFocusEffect, useLocalSearchParams } from "expo-router";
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
import { Camera, Check, CheckCheck, CircleCheck, ClipboardList, Clock, ImageIcon, Mic, Paperclip, Pause, Play, Send, type LucideIcon } from "lucide-react-native";
import { useT } from "../i18n";
import { API_BASE } from "../lib/api";
import { enqueue, fileUrl, flushChat, markRead, outboxItems, subscribeOutbox, taskDone, thread, type MessageItem } from "../lib/chat";
import { SessionGoneError } from "../lib/owned-list";
import { MAX_VOICE_MS, formatDuration, pendingFor, voiceFile, type Outgoing } from "../lib/chat-core";
import { readMark, threadName } from "../lib/chat-view";
import { useUnlocked } from "../lib/lock";
import { formatDate, formatTime } from "../lib/format";
import { getMe, getToken } from "../lib/session";
import { useAsync } from "../lib/use-async";
import { font } from "./theme";
import { useTheme } from "./theme-context";
import { StateLoading } from "./states-v2";
import { ErrorNote, LoadError } from "./chat-v2";
import { Chip, Header, v2text } from "./v2";

// HV-7 (4-qism): suhbat v2 (dizayn: 12 Chat). Mantiq eski ekran (app/chat/[id].tsx → ChatThreadV1) bilan aynan bir xil:
// yuklash, har 10 soniyada flushChat + yangilash, oflayn navbat (enqueue/subscribeOutbox), oʻqildi belgisi (markRead),
// rasm (kamera/galereya), ovozli xabar (bosib turib, ≤ 2 daqiqa), topshiriq «Bajarildi».
// Dizayndagi «onlayn» holati API’da yoʻq — koʻrsatilmaydi; ✓✓ — faqat barcha qabul qiluvchilar oʻqiganda (readCount).

type Row = { kind: "msg"; m: MessageItem } | { kind: "out"; o: Outgoing };

export function ChatThreadV2() {
  const { t } = useT();
  const { p } = useTheme();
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

  const lastId = data.data?.messages.at(-1)?.id;
  const unread = data.data?.thread.unread ?? 0;
  // Ilova qulflangan (PIN ekrani ustida) boʻlsa oʻqildi belgisi qoʻyilmaydi — V1 dagidek
  const unlocked = useUnlocked();
  useEffect(() => {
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
    <KeyboardAvoidingView style={{ flex: 1, backgroundColor: p.bg }} behavior={Platform.OS === "ios" ? "padding" : undefined}>
      <Header back title={th ? threadName(th, t) : ""} sub={th?.audience === "PERSON" && th.others[0]?.roleName ? th.others[0].roleName : undefined} />
      {data.loading && !data.data ? (
        <View style={st.list}>
          <StateLoading label={t("hv.chat.loadingThread")} />
        </View>
      ) : data.error && !data.data ? (
        <View style={[st.list, { flex: 1 }]}>
          <LoadError retry={() => void reload()} />
        </View>
      ) : (
        <FlatList
          inverted
          data={rows}
          keyExtractor={(r) => (r.kind === "msg" ? `m${r.m.id}` : `o${r.o.id}`)}
          contentContainerStyle={st.list}
          keyboardShouldPersistTaps="handled"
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
                onDone={() => taskDone(item.m.id).then(reload, () => setError(t("chat.sendFailed")))}
              />
            )
          }
        />
      )}
      <View style={[st.composer, { backgroundColor: p.card, borderTopColor: p.line, paddingBottom: insets.bottom + 10 }]}>
        {error ? <ErrorNote>{error}</ErrorNote> : null}
        <View style={st.composerRow}>
          <IconBtn label={t("chat.camera")} icon={Camera} onPress={() => void pickImage(true)} />
          <IconBtn label={t("chat.gallery")} icon={ImageIcon} onPress={() => void pickImage(false)} />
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
          {body.trim() ? (
            <IconBtn
              label={t("chat.send")}
              icon={Send}
              solid
              onPress={() => {
                const text = body.trim();
                setBody("");
                void send(text, null);
              }}
            />
          ) : (
            <VoiceRecorder onRecorded={(uri) => void send(null, voiceFile(uri))} onError={setError} />
          )}
        </View>
      </View>
    </KeyboardAvoidingView>
  );
}

/** 44×44 ikonka tugmasi: shaffof (kamera, galereya) yoki toʻldirilgan (yuborish). */
function IconBtn({ label, icon: Icon, onPress, solid }: { label: string; icon: LucideIcon; onPress: () => void; solid?: boolean }) {
  const { p } = useTheme();
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      onPress={onPress}
      hitSlop={4}
      style={({ pressed }) => [st.iconBtn, solid && { backgroundColor: p.primary }, pressed && { opacity: 0.75 }]}
    >
      <Icon size={solid ? 20 : 22} strokeWidth={1.5} color={solid ? p.onPrimary : p.text2} />
    </Pressable>
  );
}

/** Bosib turib yozish: qoʻyib yuborilsa — yuboriladi; 1 soniyadan qisqa — bekor. 2 daqiqada oʻzi toʻxtaydi (eski ekran bilan bir xil). */
function VoiceRecorder({ onRecorded, onError }: { onRecorded: (uri: string) => void; onError: (m: string) => void }) {
  const { t } = useT();
  const { p } = useTheme();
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
      {recording ? <Text style={[v2text.lab, { color: p.danger, fontFamily: font.semibold }]}>{formatDuration(elapsed)}</Text> : null}
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={t("chat.voiceHold")}
        onPressIn={() => void begin()}
        onPressOut={() => void stop()}
        style={[st.iconBtn, { backgroundColor: recording ? p.danger : p.soft }]}
      >
        <Mic size={22} strokeWidth={1.5} color={recording ? p.onPrimary : p.softText} />
      </Pressable>
    </View>
  );
}

/** Xabar «pufagi» (dizayn: oʻziniki — asosiy rangda, oʻngda; kelgan — karta, chapda). */
function Shell({ mine, children, dim }: { mine: boolean; children: ReactNode; dim?: boolean }) {
  const { p } = useTheme();
  return (
    <View
      style={[
        st.bubble,
        mine ? [st.mine, { backgroundColor: p.primary }] : [st.theirs, { backgroundColor: p.card, borderColor: p.line }],
        dim && { opacity: 0.7 },
      ]}
    >
      {children}
    </View>
  );
}

/** Matn ichidagi ikonka + yozuv (fayl, topshiriq, rasm/ovoz navbatda). */
function IconText({ icon: Icon, label, color, strong }: { icon: LucideIcon; label: string; color: string; strong?: boolean }) {
  return (
    <View style={st.iconText}>
      <Icon size={16} strokeWidth={1.5} color={color} />
      <Text style={[strong ? v2text.strong : st.msgText, { color, flexShrink: 1 }]}>{label}</Text>
    </View>
  );
}

function Pending({ o }: { o: Outgoing }) {
  const { t } = useT();
  const { p } = useTheme();
  const audio = o.file?.type.startsWith("audio/") ?? false;
  return (
    <Shell mine dim>
      {o.body != null ? (
        <Text style={[st.msgText, { color: p.onPrimary }]}>{o.body}</Text>
      ) : (
        <IconText icon={audio ? Mic : ImageIcon} label={t(audio ? "hv.chat.voice" : "hv.chat.photo")} color={p.onPrimary} />
      )}
      <View style={st.meta}>
        <Clock size={12} strokeWidth={1.5} color={p.onPrimary} />
        <Text style={[st.time, { color: p.onPrimary }]}>{t("chat.queued")}</Text>
      </View>
    </Shell>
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
  onDone: () => Promise<unknown>;
}) {
  const { t } = useT();
  const { p } = useTheme();
  // «Bajarildi» ikki marta bosilsa taskDone ikki marta chaqirilmasin
  const [busy, setBusy] = useState(false);
  const busyRef = useRef(false);
  async function done() {
    if (busyRef.current) return;
    busyRef.current = true;
    setBusy(true);
    try {
      await onDone();
    } finally {
      busyRef.current = false;
      setBusy(false);
    }
  }
  const deleted = Boolean(m.deletedAt);
  const my = m.assignees.find((a) => a.employeeId === myId);
  const fg = mine ? p.onPrimary : p.text;
  const fg2 = mine ? p.onPrimary : p.text2;
  const mark = mine ? readMark(m) : null;
  return (
    <View style={{ gap: 6 }}>
      {showDay ? (
        <View style={[st.day, { backgroundColor: p.card, borderColor: p.line }]}>
          <Text style={[v2text.lab, { color: p.text2 }]}>{formatDate(m.createdAt)}</Text>
        </View>
      ) : null}
      <Shell mine={mine}>
        {showSender ? <Text style={[v2text.lab, { color: p.softText, fontFamily: font.semibold }]}>{m.senderName}</Text> : null}
        {m.replyTo ? (
          <View style={[st.quote, { borderLeftColor: mine ? p.onPrimary : p.accent }]}>
            <Text style={[v2text.lab, { color: fg, fontFamily: font.semibold }]}>{m.replyTo.senderName}</Text>
            <Text style={[v2text.lab, { color: fg2 }]} numberOfLines={2}>
              {m.replyTo.deleted ? t("chat.deleted") : m.replyTo.text}
            </Text>
          </View>
        ) : null}
        {deleted ? (
          <Text style={[st.msgText, { color: fg2, fontStyle: "italic" }]}>{t("chat.deleted")}</Text>
        ) : (
          <>
            {m.kind === "TASK" ? <IconText icon={ClipboardList} label={m.taskTitle ?? ""} color={fg} strong /> : null}
            {m.body ? <Text style={[st.msgText, { color: fg }]}>{m.body}</Text> : null}
            {m.files.map((f) =>
              f.image ? (
                <Image
                  key={f.id}
                  source={{ uri: fileUrl(API_BASE, f.id), headers }}
                  style={[st.image, { backgroundColor: p.bg }]}
                  accessibilityLabel={f.fileName}
                  resizeMode="cover"
                />
              ) : f.audio ? (
                <VoiceBubble key={f.id} uri={fileUrl(API_BASE, f.id)} headers={headers} mine={mine} />
              ) : (
                <IconText key={f.id} icon={Paperclip} label={f.fileName} color={mine ? p.onPrimary : p.info} />
              ),
            )}
            {my && (my.status === "NEW" || my.status === "IN_PROGRESS") ? (
              <Pressable
                accessibilityRole="button"
                accessibilityState={{ disabled: busy, busy }}
                disabled={busy}
                onPress={() => void done()}
                style={[st.doneBtn, { backgroundColor: p.okBg, borderColor: p.ok }, busy && { opacity: 0.6 }]}
              >
                {busy ? <ActivityIndicator color={p.ok} /> : <CircleCheck size={18} strokeWidth={1.5} color={p.ok} />}
                <Text style={[v2text.section, { color: p.ok }]}>{t("chat.markDone")}</Text>
              </Pressable>
            ) : my?.status === "DONE" ? (
              <View style={{ alignSelf: "flex-start" }}>
                <Chip tone="ok" icon={CircleCheck} label={t("chat.done")} />
              </View>
            ) : null}
          </>
        )}
        <View style={st.meta}>
          <Text style={[st.time, { color: fg2 }]}>{formatTime(m.createdAt)}</Text>
          {mark === "read" ? (
            <View accessible accessibilityLabel={t("hv.chat.read")}>
              <CheckCheck size={14} strokeWidth={1.5} color={fg2} />
            </View>
          ) : mark === "sent" ? (
            <View accessible accessibilityLabel={t("hv.chat.sent")}>
              <Check size={14} strokeWidth={1.5} color={fg2} />
            </View>
          ) : null}
        </View>
      </Shell>
    </View>
  );
}

function VoiceBubble({ uri, headers, mine }: { uri: string; headers: Record<string, string> | undefined; mine: boolean }) {
  const { t } = useT();
  const { p } = useTheme();
  const player = useAudioPlayer({ uri, headers });
  const status = useAudioPlayerStatus(player);
  const playing = status.playing;
  const fg = mine ? p.onPrimary : p.softText;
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
      style={[st.voice, { backgroundColor: mine ? p.accent : p.soft }]}
    >
      {playing ? <Pause size={20} strokeWidth={1.5} color={fg} /> : <Play size={20} strokeWidth={1.5} color={fg} />}
      <Text style={[v2text.lab, { color: fg }]}>
        {formatDuration(status.currentTime * 1000)} / {formatDuration((status.duration || 0) * 1000)}
      </Text>
    </Pressable>
  );
}

const st = StyleSheet.create({
  list: { paddingHorizontal: 16, paddingVertical: 12, gap: 8 },
  bubble: { maxWidth: "78%", paddingHorizontal: 12, paddingVertical: 9, gap: 4 },
  mine: { alignSelf: "flex-end", borderTopLeftRadius: 16, borderTopRightRadius: 16, borderBottomLeftRadius: 16, borderBottomRightRadius: 4 },
  theirs: { alignSelf: "flex-start", borderWidth: 1, borderTopLeftRadius: 16, borderTopRightRadius: 16, borderBottomRightRadius: 16, borderBottomLeftRadius: 4 },
  msgText: { fontFamily: font.regular, fontSize: 14, lineHeight: 20 },
  time: { fontFamily: font.regular, fontSize: 11, lineHeight: 14, opacity: 0.85 },
  meta: { flexDirection: "row", alignItems: "center", gap: 4, alignSelf: "flex-end" },
  iconText: { flexDirection: "row", alignItems: "center", gap: 6 },
  day: { alignSelf: "center", borderWidth: 1, borderRadius: 999, paddingHorizontal: 10, paddingVertical: 2 },
  quote: { borderLeftWidth: 2, paddingLeft: 8 },
  image: { width: 220, height: 160, borderRadius: 10 },
  voice: { flexDirection: "row", alignItems: "center", gap: 8, minHeight: 44, paddingHorizontal: 10, borderRadius: 10 },
  doneBtn: { flexDirection: "row", alignItems: "center", gap: 6, minHeight: 44, borderWidth: 1, borderRadius: 12, paddingHorizontal: 12, alignSelf: "flex-start" },
  composer: { gap: 8, paddingHorizontal: 12, paddingTop: 8, borderTopWidth: 1 },
  composerRow: { flexDirection: "row", alignItems: "flex-end", gap: 8 },
  iconBtn: { width: 44, height: 44, borderRadius: 12, alignItems: "center", justifyContent: "center" },
  input: { flex: 1, minHeight: 44, maxHeight: 120, borderWidth: 1, borderRadius: 12, paddingHorizontal: 12, paddingTop: 11, paddingBottom: 11, fontSize: 15, fontFamily: font.regular },
});
