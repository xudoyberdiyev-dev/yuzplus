import { useCallback, type ReactNode } from "react";
import { ActivityIndicator, Pressable, StyleSheet, Text, View, type PressableProps, type StyleProp, type ViewStyle } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { ChevronLeft, CloudCheck, CloudOff, CloudUpload, type LucideIcon } from "lucide-react-native";
import { router, useFocusEffect } from "expo-router";
import { setStatusBarStyle } from "expo-status-bar";
import { useT } from "../i18n";
import { useQueueInfo } from "../lib/use-queue";
import { syncView } from "../lib/queue-core";
import { font } from "./theme";
import { toneColors, type Tone } from "./palette";
import { useTheme } from "./theme-context";

// HV-1: haydovchi ilovasi v2 qurilish bloklari (dizayn: design/haydovchi-v2). Ranglar faqat useTheme().p dan.

/** «100+ Haydovchi» belgisi (sarlavhada). */
export function BrandMark() {
  const { p } = useTheme();
  const { t } = useT();
  return (
    <View style={s.row} accessible accessibilityLabel={`100+ ${t("hv.brand")}`}>
      <View style={[s.brand, { backgroundColor: p.brand }]}>
        <Text style={[s.brandText, { color: p.onPrimary }]}>100+</Text>
      </View>
      <Text style={[s.brandRole, { color: p.headText }]}>{t("hv.brand")}</Text>
    </View>
  );
}

/** Katta «100+ Haydovchi» belgisi (HV-8: Kirish — toʻq fonda, PIN — oddiy fonda). */
export function BrandLarge({ size = "lg", onHead }: { size?: "lg" | "md"; onHead?: boolean }) {
  const { p } = useTheme();
  const { t } = useT();
  const lg = size === "lg";
  return (
    <View style={[s.row, { gap: 8 }]} accessible accessibilityLabel={`100+ ${t("hv.brand")}`}>
      <View style={[lg ? s.brandLg : s.brandMd, { backgroundColor: p.brand }]}>
        <Text style={[s.brandBigText, { color: p.onPrimary, fontSize: lg ? 20 : 16 }]}>100+</Text>
      </View>
      <Text style={[s.brandRole, { color: onHead ? p.headText : p.text, fontSize: lg ? 18 : 15 }]}>{t("hv.brand")}</Text>
    </View>
  );
}

/** Holat chipi: ikonka + soʻz + rang. */
export function Chip({ label, tone = "neutral", icon: Icon }: { label: string; tone?: Tone; icon?: LucideIcon }) {
  const { p } = useTheme();
  const c = toneColors(p, tone);
  return (
    <View style={[s.chip, { backgroundColor: c.bg }]}>
      {Icon ? <Icon size={13} strokeWidth={1.5} color={c.fg} /> : null}
      <Text style={[s.chipText, { color: c.fg }]} numberOfLines={1}>
        {label}
      </Text>
    </View>
  );
}

/** Oflayn navbat holati (HV-2): Yuborildi / Yuborilmoqda / Internet yoʻq / Navbatda. */
export function SyncChip() {
  const { count, flushing, offline } = useQueueInfo();
  const { t } = useT();
  switch (syncView(count, flushing, offline)) {
    case "sending":
      return <Chip tone="info" icon={CloudUpload} label={t("hv.sync.sending", { count })} />;
    case "offline":
      return <Chip tone="warn" icon={CloudOff} label={t("hv.sync.offline", { count })} />;
    case "pending":
      return <Chip tone="warn" icon={CloudOff} label={t("hv.sync.pending", { count })} />;
    default:
      return <Chip tone="accent" icon={CloudCheck} label={t("hv.sync.ok")} />;
  }
}

/** Toʻq sarlavha: brend yoki «Orqaga», oʻngda holat; ostida sarlavha va izoh. */
export function Header({
  title,
  sub,
  back,
  right,
  statusBar = true,
}: {
  title: string;
  sub?: string;
  back?: boolean | (() => void);
  right?: ReactNode;
  /** false — holat paneli rangini boshqarmaydi (Modal ichida: yopilganda orqadagi ekran sozlamasi buzilmasin) */
  statusBar?: boolean;
}) {
  const { p } = useTheme();
  const { t } = useT();
  const insets = useSafeAreaInsets();
  const onBack = typeof back === "function" ? back : () => router.back();
  // Toʻq sarlavha — holat paneli yozuvi oq; ekrandan chiqilganda eski (qora) holatga qaytadi
  useFocusEffect(
    useCallback(() => {
      if (!statusBar) return undefined;
      setStatusBarStyle("light");
      return () => setStatusBarStyle("dark");
    }, [statusBar]),
  );
  return (
    <View style={[s.header, { backgroundColor: p.head, paddingTop: insets.top + 10 }]}>
      <View style={s.between}>
        {back ? (
          <Pressable accessibilityRole="button" onPress={onBack} hitSlop={8} style={[s.row, s.back]}>
            <ChevronLeft size={22} strokeWidth={1.5} color={p.headText} />
            <Text style={[s.backText, { color: p.headText }]}>{t("hv.back")}</Text>
          </Pressable>
        ) : (
          <BrandMark />
        )}
        <View style={[s.row, { gap: 4 }]}>{right ?? <SyncChip />}</View>
      </View>
      <Text accessibilityRole="header" style={[s.title, { color: p.headText }]}>
        {title}
      </Text>
      {sub ? <Text style={[s.sub, { color: p.headText2 }]}>{sub}</Text> : null}
    </View>
  );
}

export function Card({ children, style, highlight }: { children: ReactNode; style?: StyleProp<ViewStyle>; highlight?: boolean }) {
  const { p } = useTheme();
  return (
    <View style={[s.card, { backgroundColor: p.card, borderColor: highlight ? p.accent : p.line }, highlight && s.cardHi, style]}>{children}</View>
  );
}

type BtnProps = Omit<PressableProps, "children" | "style"> & {
  label: string;
  icon?: LucideIcon;
  variant?: "primary" | "secondary" | "ghost";
  style?: StyleProp<ViewStyle>;
  /** Amal bajarilmoqda — ikonka oʻrnida aylanuvchi belgi */
  loading?: boolean;
};

/** Ekranda bitta asosiy tugma; matn — fe'l. */
export function Btn({ label, icon: Icon, variant = "primary", disabled, style, loading, ...rest }: BtnProps) {
  const { p } = useTheme();
  const primary = variant === "primary";
  const fg = primary ? p.onPrimary : variant === "ghost" ? p.softText : p.text;
  // Amal ketayotganda ikkinchi bosish yoʻq (takroriy saqlash / yuborish boʻlmasin) — eski Button kabi
  const off = !!disabled || !!loading;
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityState={{ disabled: off, busy: !!loading }}
      disabled={off}
      style={(st) => [
        primary ? s.btn : s.btn2,
        primary && { backgroundColor: p.primary },
        variant === "secondary" && { backgroundColor: p.card, borderColor: p.line, borderWidth: 1 },
        disabled && { opacity: 0.45 },
        st.pressed && !off && { opacity: 0.85 },
        style,
      ]}
      {...rest}
    >
      {loading ? <ActivityIndicator color={fg} /> : Icon ? <Icon size={20} strokeWidth={1.5} color={fg} /> : null}
      <Text style={[primary ? s.btnText : s.btn2Text, { color: fg }]}>{label}</Text>
    </Pressable>
  );
}

/** Kichik koʻrsatkich kartasi (Manzillar / Qutilar / Masofa). */
export function Stat({ label, value }: { label: string; value: string }) {
  const { p } = useTheme();
  return (
    <View style={[s.stat, { backgroundColor: p.bg }]}>
      <Text style={[s.lab, { color: p.text2 }]}>{label}</Text>
      <Text style={[s.big, { color: p.text }]}>{value}</Text>
    </View>
  );
}

/** Roʻyxat qatori (Yana ekrani): ikonka, sarlavha, izoh, oʻngda qiymat/strelka. */
export function ListRow({
  icon: Icon,
  title,
  sub,
  right,
  onPress,
  danger,
  disabled,
}: {
  icon: LucideIcon;
  title: string;
  sub?: string;
  right?: ReactNode;
  onPress?: () => void;
  danger?: boolean;
  disabled?: boolean;
}) {
  const { p } = useTheme();
  return (
    <Pressable
      accessibilityRole={onPress ? "button" : undefined}
      accessibilityState={onPress ? { disabled: !!disabled } : undefined}
      disabled={!onPress || disabled}
      onPress={onPress}
      style={(st) => [s.listRow, (st.pressed || disabled) && { opacity: 0.6 }]}
    >
      <View style={[s.listIcon, { backgroundColor: danger ? p.dangerBg : p.soft }]}>
        <Icon size={20} strokeWidth={1.5} color={danger ? p.danger : p.softText} />
      </View>
      <View style={{ flex: 1 }}>
        <Text style={[s.listTitle, { color: danger ? p.danger : p.text }]}>{title}</Text>
        {sub ? <Text style={[s.lab, { color: p.text2 }]}>{sub}</Text> : null}
      </View>
      {right}
    </Pressable>
  );
}

/** Segmentli tanlov (til, koʻrinish). */
export function Segmented<T extends string>({ value, options, onChange }: { value: T; options: readonly { value: T; label: string }[]; onChange: (v: T) => void }) {
  const { p } = useTheme();
  return (
    <View accessibilityRole="radiogroup" style={[s.seg, { backgroundColor: p.bg, borderColor: p.line }]}>
      {options.map((o) => {
        const on = o.value === value;
        return (
          <Pressable
            key={o.value}
            accessibilityRole="radio"
            accessibilityState={{ checked: on }}
            onPress={() => onChange(o.value)}
            style={[s.segItem, on && { backgroundColor: p.card }]}
          >
            <Text style={[s.segText, { color: on ? p.softText : p.text2 }]} numberOfLines={1}>
              {o.label}
            </Text>
          </Pressable>
        );
      })}
    </View>
  );
}

export const v2text = StyleSheet.create({
  lab: { fontFamily: font.regular, fontSize: 12, lineHeight: 16 },
  body: { fontFamily: font.regular, fontSize: 15, lineHeight: 21 },
  strong: { fontFamily: font.semibold, fontSize: 15, lineHeight: 21 },
  section: { fontFamily: font.semibold, fontSize: 13, lineHeight: 18 },
});

const s = StyleSheet.create({
  row: { flexDirection: "row", alignItems: "center", gap: 8 },
  between: { flexDirection: "row", alignItems: "center", justifyContent: "space-between", gap: 8, minHeight: 44 },
  brand: { borderRadius: 7, paddingHorizontal: 7, paddingVertical: 3 },
  brandText: { fontFamily: font.semibold, fontSize: 13 },
  brandRole: { fontFamily: font.semibold, fontSize: 13 },
  brandLg: { borderRadius: 10, paddingHorizontal: 11, paddingVertical: 6 },
  brandMd: { borderRadius: 9, paddingHorizontal: 9, paddingVertical: 4 },
  brandBigText: { fontFamily: font.bold },
  chip: { flexDirection: "row", alignItems: "center", gap: 4, borderRadius: 999, paddingHorizontal: 8, paddingVertical: 3 },
  chipText: { fontFamily: font.medium, fontSize: 11 },
  header: { paddingLeft: 16, paddingRight: 12, paddingBottom: 14 },
  back: { minHeight: 44, marginLeft: -6, gap: 2 },
  backText: { fontFamily: font.medium, fontSize: 14 },
  title: { fontFamily: font.semibold, fontSize: 20, lineHeight: 25, marginTop: 8 },
  sub: { fontFamily: font.regular, fontSize: 12, marginTop: 2 },
  card: { borderWidth: 1, borderRadius: 14, paddingHorizontal: 14, paddingVertical: 12 },
  cardHi: { borderWidth: 1.5, padding: 16 },
  btn: { flexDirection: "row", alignItems: "center", justifyContent: "center", gap: 8, minHeight: 54, paddingHorizontal: 16, borderRadius: 14 },
  btnText: { fontFamily: font.semibold, fontSize: 16 },
  btn2: { flexDirection: "row", alignItems: "center", justifyContent: "center", gap: 8, minHeight: 48, paddingHorizontal: 14, borderRadius: 12 },
  btn2Text: { fontFamily: font.semibold, fontSize: 14 },
  stat: { flex: 1, borderRadius: 10, padding: 10 },
  lab: { fontFamily: font.regular, fontSize: 12, lineHeight: 16 },
  big: { fontFamily: font.semibold, fontSize: 18, lineHeight: 24 },
  listRow: { flexDirection: "row", alignItems: "center", gap: 12, minHeight: 56, paddingVertical: 8 },
  listIcon: { width: 40, height: 40, borderRadius: 12, alignItems: "center", justifyContent: "center" },
  listTitle: { fontFamily: font.medium, fontSize: 15, lineHeight: 20 },
  seg: { flexDirection: "row", gap: 4, borderWidth: 1, borderRadius: 12, padding: 4 },
  segItem: { flex: 1, minHeight: 40, borderRadius: 9, alignItems: "center", justifyContent: "center", paddingHorizontal: 4 },
  segText: { fontFamily: font.semibold, fontSize: 13 },
});
