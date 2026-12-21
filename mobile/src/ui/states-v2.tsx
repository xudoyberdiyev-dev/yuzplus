import type { ReactNode } from "react";
import { StyleSheet, Text, View, type StyleProp, type ViewStyle } from "react-native";
import { CircleAlert, Clock, CloudOff, Lock, type LucideIcon } from "lucide-react-native";
import { useT } from "../i18n";
import { font } from "./theme";
import { toneColors, type Tone } from "./palette";
import { useTheme } from "./theme-context";
import { Btn } from "./v2";

// HV-7 «Holatlar» (dizayn: design/haydovchi-v2/gen.py → «# 15 Holatlar», st_card):
// ikonka kvadrati + sarlavha (nima boʻldi) + izoh (nima qilish kerak) + ixtiyoriy tugma. Ranglar faqat useTheme().p.

type Action = { label: string; onPress: () => void; icon?: LucideIcon; variant?: "primary" | "secondary" };

type StateCardProps = {
  icon: LucideIcon;
  tone: Tone;
  title: string;
  text?: string;
  action?: Action;
  /** Sarlavha ostidagi qoʻshimcha (masalan, skelet chiziqlar) */
  extra?: ReactNode;
  /** «alert» — xato (ekran oʻquvchi darhol oʻqiydi), «progressbar» — yuklanish */
  role?: "alert" | "progressbar";
  style?: StyleProp<ViewStyle>;
};

/** Umumiy holat kartasi — qolgan holatlar shu asosda. */
export function StateCard({ icon: Icon, tone, title, text, action, extra, role, style }: StateCardProps) {
  const { p } = useTheme();
  const c = toneColors(p, tone);
  return (
    <View style={[s.card, { backgroundColor: p.card, borderColor: p.line }, style]}>
      <View
        style={s.info}
        accessible
        accessibilityRole={role}
        accessibilityLiveRegion={role === "alert" ? "assertive" : undefined}
        accessibilityLabel={text ? `${title}. ${text}` : title}
        accessibilityState={role === "progressbar" ? { busy: true } : undefined}
      >
        <View style={[s.icon, { backgroundColor: c.bg }]}>
          <Icon size={28} strokeWidth={1.5} color={c.fg} />
        </View>
        <Text style={[s.head, { color: p.text }]}>{title}</Text>
        {text ? <Text style={[s.text, { color: p.text2 }]}>{text}</Text> : null}
        {extra}
      </View>
      {action ? <Btn label={action.label} icon={action.icon} variant={action.variant ?? "secondary"} onPress={action.onPress} /> : null}
    </View>
  );
}

/** Yuklanish: soat ikonkasi + «… yuklanmoqda» + skelet chiziqlar. */
export function StateLoading({ label, style }: { label: string; style?: StyleProp<ViewStyle> }) {
  const { p } = useTheme();
  return (
    <StateCard
      icon={Clock}
      tone="accent"
      title={label}
      role="progressbar"
      style={style}
      extra={
        <View style={s.skeleton} importantForAccessibility="no-hide-descendants">
          <View style={[s.bar, { width: "80%", backgroundColor: p.line }]} />
          <View style={[s.bar, { width: "60%", backgroundColor: p.line }]} />
        </View>
      }
    />
  );
}

/** Yuklash xatosi: nima boʻldi + nima qilish kerak + «Qayta urinish». */
export function StateError({ retry, text, style }: { retry: () => void; text?: string; style?: StyleProp<ViewStyle> }) {
  const { t } = useT();
  return (
    <StateCard
      icon={CircleAlert}
      tone="danger"
      title={t("hv.state.errorTitle")}
      text={text ?? t("hv.state.errorHint")}
      role="alert"
      action={{ label: t("common.retry"), onPress: retry }}
      style={style}
    />
  );
}

/** Boʻsh holat (reys yoʻq, xabar yoʻq …). */
export function StateEmpty({ icon, title, text, action, style }: { icon: LucideIcon; title: string; text?: string; action?: Action; style?: StyleProp<ViewStyle> }) {
  return <StateCard icon={icon} tone="neutral" title={title} text={text} action={action} style={style} />;
}

/** Internet yoʻq: ish davom etadi, navbat oʻzi yuboriladi. */
export function StateOffline({ title, text, action, extra, style }: { title: string; text: string; action?: Action; extra?: ReactNode; style?: StyleProp<ViewStyle> }) {
  return <StateCard icon={CloudOff} tone="warn" title={title} text={text} action={action} extra={extra} style={style} />;
}

/** Ruxsat yoʻq (kamera, joylashuv, boʻlim): nima uchun kerak + qayerda yoqiladi. */
export function StateNoAccess({ title, text, action, icon = Lock, style }: { title: string; text: string; action?: Action; icon?: LucideIcon; style?: StyleProp<ViewStyle> }) {
  return <StateCard icon={icon} tone="warn" title={title} text={text} action={action} style={style} />;
}

/** Sarlavhasiz butun ekran holati (birinchi yuklanish): fon + holat kartasi oʻrtada. */
export function StateScreen({ children }: { children: ReactNode }) {
  const { p } = useTheme();
  return <View style={[s.screen, { backgroundColor: p.bg }]}>{children}</View>;
}

const s = StyleSheet.create({
  screen: { flex: 1, justifyContent: "center", padding: 16 },
  card: { borderWidth: 1, borderRadius: 18, padding: 18, gap: 10 },
  info: { gap: 10 },
  icon: { width: 56, height: 56, borderRadius: 16, alignItems: "center", justifyContent: "center" },
  head: { fontFamily: font.semibold, fontSize: 17, lineHeight: 23 },
  text: { fontFamily: font.regular, fontSize: 14, lineHeight: 21 },
  skeleton: { gap: 8, marginTop: 4 },
  bar: { height: 12, borderRadius: 6 },
});
