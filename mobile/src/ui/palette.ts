// HV-1: haydovchi ilovasi v2 ranglari — kunduzgi va tungi (dizayn: design/haydovchi-v2/gen.py → THEME).
// v2 komponentlarida HEX yozilmaydi: faqat shu palitra (useTheme().p).

export type Palette = {
  /** Ekran foni */
  bg: string;
  /** Karta foni */
  card: string;
  /** Chiziq / chegara */
  line: string;
  /** Asosiy matn */
  text: string;
  /** Ikkinchi darajali matn */
  text2: string;
  /** Sarlavha (header) foni va matni */
  head: string;
  headText: string;
  headText2: string;
  /** Asosiy tugma */
  primary: string;
  onPrimary: string;
  /** Urgʻu (tanlangan, faol) */
  accent: string;
  /** Brend belgisi «100+» foni */
  brand: string;
  soft: string;
  softText: string;
  ok: string;
  okBg: string;
  warn: string;
  warnBg: string;
  danger: string;
  dangerBg: string;
  info: string;
  infoBg: string;
  map: string;
  road: string;
  overlay: string;
};

export const palettes: Record<"light" | "dark", Palette> = {
  light: {
    bg: "#F5F7F8",
    card: "#FFFFFF",
    line: "#E2E8F0",
    text: "#172B2A",
    text2: "#5B6B6A",
    head: "#123C3A",
    headText: "#FFFFFF",
    headText2: "#A9C7C3",
    primary: "#0F766E",
    onPrimary: "#FFFFFF",
    accent: "#0D9488",
    brand: "#0D9488",
    soft: "#DDF5EE",
    softText: "#0F766E",
    ok: "#15803D",
    okBg: "#F0FDF4",
    warn: "#B45309",
    warnBg: "#FFFBEB",
    danger: "#B91C1C",
    dangerBg: "#FEF2F2",
    info: "#1D4ED8",
    infoBg: "#EFF6FF",
    map: "#E8F0EE",
    road: "#FFFFFF",
    overlay: "rgba(18,43,42,0.45)",
  },
  dark: {
    bg: "#0E1716",
    card: "#16211F",
    line: "#26332F",
    text: "#E6EFED",
    text2: "#A3B5B2",
    head: "#0A1C1A",
    headText: "#E6EFED",
    headText2: "#93B8B3",
    primary: "#0F766E",
    onPrimary: "#FFFFFF",
    accent: "#2DD4BF",
    brand: "#0D9488",
    soft: "#123A36",
    softText: "#5EEAD4",
    ok: "#4ADE80",
    okBg: "#10291B",
    warn: "#FBBF24",
    warnBg: "#2D2210",
    danger: "#F87171",
    dangerBg: "#2E1516",
    info: "#7AB4FF",
    infoBg: "#14213A",
    map: "#13201E",
    road: "#22302D",
    overlay: "rgba(0,0,0,0.6)",
  },
};

/** Foydalanuvchi tanlovi: tizimga ergashish yoki qatʼiy kunduzgi/tungi. */
export type ThemePref = "system" | "light" | "dark";
export const THEME_PREFS: readonly ThemePref[] = ["system", "light", "dark"];

export function parseThemePref(v: string | null | undefined): ThemePref {
  return v === "light" || v === "dark" || v === "system" ? v : "system";
}

/** Tanlov + tizim holati → amaldagi mavzu. Tizim nomaʼlum boʻlsa — kunduzgi. */
export function resolveScheme(pref: ThemePref, system: string | null | undefined): "light" | "dark" {
  if (pref === "light" || pref === "dark") return pref;
  return system === "dark" ? "dark" : "light";
}

/** Kalit oʻchiq — doim kunduzgi (hozirgi ilova oʻzgarmaydi); yoqilgan — tanlov boʻyicha. */
export function effectiveScheme(newUi: boolean, pref: ThemePref, system: string | null | undefined): "light" | "dark" {
  return newUi ? resolveScheme(pref, system) : "light";
}

/** HV-2: Appearance.setColorScheme qiymati. Kalit oʻchiq — «light»; tizim boʻyicha — «auto» (override yoʻq). */
export function appearanceOverride(newUi: boolean, pref: ThemePref): "light" | "dark" | "auto" {
  if (!newUi) return "light";
  return pref === "system" ? "auto" : pref;
}

/** Holat chipi turlari → (fon, matn) juftligi. */
export type Tone = "ok" | "warn" | "danger" | "accent" | "neutral" | "info";

export function toneColors(p: Palette, tone: Tone): { bg: string; fg: string } {
  switch (tone) {
    case "ok":
      return { bg: p.okBg, fg: p.ok };
    case "warn":
      return { bg: p.warnBg, fg: p.warn };
    case "danger":
      return { bg: p.dangerBg, fg: p.danger };
    case "accent":
      return { bg: p.soft, fg: p.softText };
    case "info":
      return { bg: p.infoBg, fg: p.info };
    default:
      return { bg: p.bg, fg: p.text2 };
  }
}
