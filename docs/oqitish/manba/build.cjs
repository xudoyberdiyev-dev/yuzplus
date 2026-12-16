/* eslint-disable */
// OQ-3: rol boʻyicha oʻqitish prezentatsiyasi (PPTX) — `node build.cjs <rol.json> [...]`.
// Manba: shu papkadagi <NN-rol>.json (mazmun) + shots/<NN-rol>/*.jpg (OQ-1 skrinshotlari, namuna maʼlumot).
// Natija: ../<NN-rol>.pptx. PDF: `python <pptx skill>/scripts/office/soffice.py --headless --convert-to pdf`.
const path = require("path");
const fs = require("fs");
const pptxgen = require("pptxgenjs");
const React = require("react");
const { renderToStaticMarkup } = require("react-dom/server");
const sharp = require("sharp");
const lu = require("react-icons/lu");

const SKILL = process.env.PPTX_SKILL;
const { applyTheme } = require(path.join(SKILL, "scripts/apply_theme.js"));

const HEX = {
  brand: "123B38",
  teal: "0F766E",
  tint: "EEF5F4",
  line: "D5E3E1",
  text: "1B2B29",
  muted: "5B6B69",
  amber: "B45309",
  amberTint: "FEF3E2",
  red: "B42318",
  redTint: "FDECEA",
  green: "15803D",
};
const THEME = {
  name: "100+ oʻqitish",
  headFontFace: "Inter",
  bodyFontFace: "Inter",
  colors: {
    dk1: HEX.text,
    lt1: "FFFFFF",
    dk2: HEX.brand,
    lt2: HEX.tint,
    accent1: HEX.teal,
    accent2: HEX.amber,
    accent3: HEX.red,
    accent4: HEX.green,
    accent5: HEX.muted,
    accent6: HEX.line,
    hlink: HEX.teal,
    folHlink: HEX.brand,
  },
};
const MONO = "JetBrains Mono";
const W = 13.333;
const H = 7.5;

const iconCache = new Map();
async function icon(name, color) {
  const key = `${name}:${color}`;
  if (iconCache.has(key)) return iconCache.get(key);
  const Cmp = lu[name] || lu.LuCircle;
  const svg = renderToStaticMarkup(React.createElement(Cmp, { size: 256, color: `#${color}`, strokeWidth: 1.5 }));
  const buf = await sharp(Buffer.from(svg)).png().toBuffer();
  const data = "image/png;base64," + buf.toString("base64");
  iconCache.set(key, data);
  return data;
}

function defineLayouts(pres, C, roleTitle) {
  const footer = [
    { text: { text: `100+ · ${roleTitle}`, options: { x: 0.5, y: 7.02, w: 6, h: 0.3, fontSize: 10, color: C.accent5, margin: 0 } } },
  ];
  pres.defineSlideMaster({
    title: "Muqova",
    background: { color: HEX.brand },
    objects: [],
  });
  pres.defineSlideMaster({
    title: "Boʻlim",
    background: { color: HEX.brand },
    objects: [
      { placeholder: { options: { name: "title", type: "title", x: 0.8, y: 3.0, w: 11.7, h: 1.2, fontSize: 44, bold: true, color: C.background1, margin: 0, valign: "top", align: "left" }, text: "" } },
      { placeholder: { options: { name: "body", type: "body", x: 0.8, y: 4.25, w: 11.7, h: 1.2, fontSize: 18, color: C.background2, margin: 0, valign: "top", align: "left" }, text: "" } },
    ],
    slideNumber: { x: 12.3, y: 7.02, w: 0.6, h: 0.3, fontSize: 10, color: C.background2, align: "right" },
  });
  pres.defineSlideMaster({
    title: "Sarlavha",
    background: { color: "FFFFFF" },
    margin: [0.5, 0.5, 0.6, 0.5],
    objects: [
      ...footer,
      { placeholder: { options: { name: "title", type: "title", x: 0.5, y: 0.35, w: 12.3, h: 0.75, fontSize: 30, bold: true, color: C.text2, margin: 0, valign: "middle", align: "left" }, text: "" } },
    ],
    slideNumber: { x: 12.3, y: 7.02, w: 0.6, h: 0.3, fontSize: 10, color: C.accent5, align: "right" },
  });
}

// Skrinshot: "00-login.jpg" (fayl) yoki "/cash/close" ("/orders#karta") — manifest.json dagi yoʻl (va turi) boʻyicha.
function shotPath(dir, R, ref) {
  if (!ref) return null;
  let shots = R.shots;
  const m = /^@([^:]+):(.*)$/.exec(ref);
  if (m) {
    shots = m[1];
    ref = m[2];
  }
  if (!ref.startsWith("/")) {
    const p = path.join(dir, "shots", ref);
    return fs.existsSync(p) ? p : null;
  }
  const [want, kind = "sahifa"] = ref.split("#");
  const mf = path.join(dir, "shots", shots, "manifest.json");
  if (!fs.existsSync(mf)) return null;
  const items = JSON.parse(fs.readFileSync(mf, "utf8")).items;
  const hit =
    (kind === "amal" ? items.filter((i) => i.path === want && i.kind === kind).pop() : items.find((i) => i.path === want && i.kind === kind)) ||
    (kind === "karta" ? items.find((i) => i.kind === "karta" && i.path.startsWith(want + "/")) : null);
  if (!hit) return null;
  const p = path.join(dir, "shots", shots, hit.file);
  return fs.existsSync(p) ? p : null;
}

// Rasmni nisbatini saqlab qutiga joylaydi (telefon skrinshoti tik — markazda, ramka bilan).
async function placeImg(pres, s, file, x, y, w, h, name) {
  const m = await sharp(file).metadata();
  const r = Math.min(w / m.width, h / m.height);
  const iw = m.width * r;
  const ih = m.height * r;
  const ix = x + (w - iw) / 2;
  const iy = y + (h - ih) / 2;
  if (iw < w - 0.05) s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x, y, w, h, fill: { color: HEX.tint }, line: { color: HEX.tint }, rectRadius: 0.1 });
  s.addImage({ path: file, x: ix, y: iy, w: iw, h: ih, objectName: name, altText: name });
  s.addShape(pres.shapes.RECTANGLE, { x: ix, y: iy, w: iw, h: ih, fill: { type: "none" }, line: { color: HEX.line, width: 0.75 } });
}

// Bir nechta skrinshot (masalan, telefon ekranlari) — qutini teng boʻlib, yonma-yon.
async function placeImgs(pres, s, files, x, y, w, h, name) {
  if (files.length === 1) return placeImg(pres, s, files[0], x, y, w, h, name);
  const gap = 0.25;
  const cw = (w - gap * (files.length - 1)) / files.length;
  for (let i = 0; i < files.length; i++) await placeImg(pres, s, files[i], x + i * (cw + gap), y, cw, h, `${name} (${i + 1})`);
}
const shotList = (dir, R, o) => (o.shots || [o.shot]).map((r) => shotPath(dir, R, r)).filter(Boolean);

// Variantlar tartibi: toʻgʻri javob har doim bir joyda turmasin (barqaror, savol raqamiga bogʻliq).
function shuffled(q, idx) {
  const order = q.opts.map((_, i) => i);
  let seed = (idx + 1) * 7919 + q.q.length;
  for (let i = order.length - 1; i > 0; i--) {
    seed = (seed * 1103515245 + 12345) % 2147483648;
    const j = seed % (i + 1);
    [order[i], order[j]] = [order[j], order[i]];
  }
  return { opts: order.map((i) => q.opts[i]), ans: order.indexOf(q.ans) };
}
module.exports = { shuffled };

async function build(file) {
  const dir = path.dirname(path.resolve(file));
  const R = JSON.parse(fs.readFileSync(file, "utf8"));
  R.pages = R.pages.filter((p) => p.keep || shotList(dir, R, p).length || (console.warn(`  skrinshot yoʻq: ${p.shot}`), false));
  const pres = new pptxgen();
  pres.layout = "LAYOUT_WIDE";
  pres.theme = { headFontFace: THEME.headFontFace, bodyFontFace: THEME.bodyFontFace };
  pres.title = `100+ · ${R.role} — oʻqitish qoʻllanmasi`;
  pres.author = "100+";
  pres.company = "100+";
  const C = pres.SchemeColor;
  defineLayouts(pres, C, R.role);

  const section = (title) => pres.addSection({ title });
  let sec = "Kirish";
  const slide = (master) => pres.addSlide({ masterName: master, sectionTitle: sec });
  const title = (s, t) => s.addText(t, { placeholder: "title" });

  // 1. Muqova
  section(sec);
  {
    const s = slide("Muqova");
    s.addImage({ data: await icon(R.icon || "LuUser", "FFFFFF"), x: 0.8, y: 1.0, w: 0.9, h: 0.9, objectName: "Rol belgisi" });
    s.addText("100+ · xodimlar uchun qoʻllanma", { x: 0.8, y: 2.3, w: 11.7, h: 0.5, fontSize: 18, color: C.background2, margin: 0, isTextBox: true });
    s.addText(R.role, { x: 0.8, y: 2.85, w: 11.7, h: 1.3, fit: "shrink", fontSize: R.role.length > 16 ? 40 : 60, bold: true, color: C.background1, margin: 0, isTextBox: true, fontFace: "Inter" });
    s.addText(R.tagline, { x: 0.8, y: 4.25, w: 10.5, h: 1.0, fontSize: 20, color: C.background2, margin: 0, valign: "top", isTextBox: true });
    s.addText(`Namuna maʼlumot asosida · ${R.date || "Dekabr 2026"}`, { x: 0.8, y: 6.6, w: 8, h: 0.4, fontSize: 12, color: C.background2, margin: 0, isTextBox: true });
  }

  // 2. Mundarija
  {
    const s = slide("Sarlavha");
    title(s, "Qoʻllanmada nima bor");
    const items = [
      ["LuUserCheck", "Bu rol nima qiladi", "Vazifalar va ish joyi"],
      ["LuLayoutGrid", "Sahifalar", `${R.pages.length} ta sahifa: tugma va maydonlar`],
      ["LuListOrdered", "Kundalik ishlar", `${R.scenarios.length} ta ssenariy, qadam-baqadam`],
      ["LuTriangleAlert", "Koʻp uchraydigan xatolar", `${R.errors.length} ta xato va yechimi`],
      ["LuCircleHelp", "Oʻzingizni tekshiring", `${R.quiz.length} ta savol`],
    ];
    for (let i = 0; i < items.length; i++) {
      const y = 1.45 + i * 1.07;
      s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x: 0.5, y, w: 12.3, h: 0.9, fill: { color: C.background2 }, line: { color: C.background2 }, rectRadius: 0.12, objectName: `Band ${i + 1}` });
      s.addShape(pres.shapes.OVAL, { x: 0.75, y: y + 0.15, w: 0.6, h: 0.6, fill: { color: C.accent1 }, line: { color: C.accent1 } });
      s.addImage({ data: await icon(items[i][0], "FFFFFF"), x: 0.89, y: y + 0.29, w: 0.32, h: 0.32 });
      s.addText(`${i + 1}. ${items[i][1]}`, { x: 1.6, y: y + 0.1, w: 6.2, h: 0.7, fontSize: 20, bold: true, color: C.text2, margin: 0, valign: "middle", isTextBox: true });
      s.addText(items[i][2], { x: 7.8, y: y + 0.1, w: 4.8, h: 0.7, fontSize: 16, color: C.accent5, margin: 0, valign: "middle", isTextBox: true });
    }
  }

  // 3. Bu rol nima qiladi
  sec = "Bu rol nima qiladi";
  section(sec);
  {
    const s = slide("Sarlavha");
    title(s, `${R.role} nima qiladi`);
    const n = R.duties.length;
    const cols = n <= 3 ? n : n === 4 ? 2 : 3;
    const rows = Math.ceil(n / cols);
    const gap = 0.3;
    const cw = (12.3 - gap * (cols - 1)) / cols;
    const top = 1.4;
    const avail = 4.75;
    const ch = (avail - gap * (rows - 1)) / rows;
    for (let i = 0; i < n; i++) {
      const d = R.duties[i];
      const x = 0.5 + (i % cols) * (cw + gap);
      const y = top + Math.floor(i / cols) * (ch + gap);
      s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x, y, w: cw, h: ch, fill: { color: C.background2 }, line: { color: C.background2 }, rectRadius: 0.12, objectName: `Vazifa ${i + 1}` });
      s.addShape(pres.shapes.OVAL, { x: x + 0.3, y: y + 0.3, w: 0.6, h: 0.6, fill: { color: C.accent1 }, line: { color: C.accent1 } });
      s.addImage({ data: await icon(d.icon, "FFFFFF"), x: x + 0.44, y: y + 0.44, w: 0.32, h: 0.32 });
      s.addText(d.title, { x: x + 1.1, y: y + 0.25, w: cw - 1.3, h: 0.7, fontSize: 18, bold: true, color: C.text2, margin: 0, valign: "middle", isTextBox: true });
      s.addText(d.text, { x: x + 0.3, y: y + 1.05, w: cw - 0.6, h: ch - 1.2, fontSize: 15, color: C.text1, margin: 0, valign: "top", isTextBox: true });
    }
    if (R.where) {
      s.addImage({ data: await icon("LuMonitorSmartphone", HEX.teal), x: 0.5, y: 6.35, w: 0.35, h: 0.35 });
      s.addText(R.where, { x: 1.0, y: 6.3, w: 11.8, h: 0.45, fontSize: 14, color: C.accent5, margin: 0, valign: "middle", isTextBox: true });
    }
  }

  // 4. Tizimga kirish
  {
    const s = slide("Sarlavha");
    title(s, "Tizimga kirish");
    const imgs = shotList(dir, R, { shots: R.loginShots || ["00-login.jpg"] });
    if (imgs.length) await placeImgs(pres, s, imgs, 0.5, 1.35, 7.9, 4.94, "Kirish sahifasi");
    const steps = R.login || [
      "Brauzerda 100+ manzilini oching.",
      "«Login» maydoniga sizga berilgan loginni yozing.",
      "«Parol» maydoniga parolni yozing.",
      "«Kirish» tugmasini bosing.",
      "Parolni hech kimga aytmang. Unutsangiz — administratorga murojaat qiling.",
    ];
    await stepList(s, steps, 8.75, 1.4, 4.1, 5.0);
  }

  // 5. Sahifalar
  sec = "Sahifalar";
  section(sec);
  {
    const s = slide("Boʻlim");
    s.addText("Sahifalar", { placeholder: "title" });
    s.addText("Har sahifa: nima uchun kerak, qaysi tugma va maydon nima qiladi", { placeholder: "body" });
  }
  for (const p of R.pages) {
    const imgs = shotList(dir, R, p);
    const img = imgs[0];
    if (!img && !p.keep) {
      console.warn(`  skrinshot yoʻq — sahifa tashlab ketildi: ${p.shot}`);
      continue;
    }
    if (p.section) {
      sec = p.section;
      section(sec);
      const d = slide("Boʻlim");
      d.addText(p.section, { placeholder: "title" });
      d.addText(p.sectionNote || "", { placeholder: "body" });
    }
    const s = slide("Sarlavha");
    title(s, p.title);
    if (img) await placeImgs(pres, s, imgs, 0.5, 1.35, 7.9, 4.94, `Skrinshot: ${p.title}`);
    else s.addShape(pres.shapes.RECTANGLE, { x: 0.5, y: 1.35, w: 7.9, h: 4.94, fill: { color: C.background2 }, line: { color: C.accent6 } });
    if (p.menu) {
      s.addImage({ data: await icon("LuMenu", HEX.muted), x: 0.5, y: 6.42, w: 0.26, h: 0.26 });
      s.addText(`Menyu: ${p.menu}`, { x: 0.85, y: 6.37, w: 7.5, h: 0.36, fontSize: 12, color: C.accent5, margin: 0, valign: "middle", isTextBox: true });
    }
    const x = 8.75;
    const w = 4.1;
    s.addText("Nima uchun", { x, y: 1.35, w, h: 0.35, fontSize: 14, bold: true, color: C.accent1, margin: 0, isTextBox: true });
    s.addText(p.why, { x, y: 1.72, w, h: 1.15, fontSize: 14, color: C.text1, margin: 0, valign: "top", isTextBox: true });
    const rows = (p.controls || []).slice(0, 5);
    if (rows.length) {
      s.addText("Tugma va maydonlar", { x, y: 2.95, w, h: 0.35, fontSize: 14, bold: true, color: C.accent1, margin: 0, isTextBox: true });
      const runs = [];
      rows.forEach(([name, what], i) => {
        runs.push({ text: name, options: { bold: true, color: HEX.brand, breakLine: true } });
        runs.push({ text: what, options: { color: HEX.text, breakLine: i < rows.length - 1, paraSpaceAfter: 6 } });
      });
      s.addText(runs, { x, y: 3.32, w, h: 3.4, fontSize: 12, margin: 0, valign: "top", isTextBox: true });
    }
  }

  // 6. Ssenariylar
  sec = "Kundalik ishlar";
  section(sec);
  {
    const s = slide("Boʻlim");
    s.addText("Kundalik ishlar", { placeholder: "title" });
    s.addText("Boshidan oxirigacha: raqamlangan qadamlar boʻyicha bajaring", { placeholder: "body" });
  }
  for (const sc of R.scenarios) {
    const s = slide("Sarlavha");
    title(s, sc.title);
    const imgs = shotList(dir, R, sc);
    const img = imgs[0];
    const listW = img ? 5.3 : 12.3;
    const longGoal = (sc.goal || "").length > (img ? 80 : 200);
    if (sc.goal) {
      s.addText([{ text: "Natija: ", options: { bold: true, color: HEX.teal } }, { text: sc.goal, options: { color: HEX.text } }], { x: 0.5, y: 1.25, w: listW, h: longGoal ? 1.0 : 0.6, fontSize: 14, margin: 0, valign: "top", isTextBox: true });
    }
    await stepList(s, sc.steps, 0.5, longGoal ? 2.35 : 1.95, listW, longGoal ? 4.45 : 4.85);
    if (img) await placeImgs(pres, s, imgs, 6.1, 1.35, 6.73, 5.3, `Skrinshot: ${sc.title}`);
    if (img && sc.shotNote) s.addText(sc.shotNote, { x: 6.1, y: 5.9, w: 6.73, h: 0.4, fontSize: 12, color: C.accent5, margin: 0, isTextBox: true });
  }

  // 7. Xatolar
  sec = "Xatolar";
  section(sec);
  {
    const s = slide("Boʻlim");
    s.addText("Koʻp uchraydigan xatolar", { placeholder: "title" });
    s.addText("Ekranda xato chiqsa — qoʻrqmang: nima boʻldi va nima qilish kerak", { placeholder: "body" });
  }
  for (let i = 0; i < R.errors.length; i += 3) {
    const part = R.errors.slice(i, i + 3);
    const s = slide("Sarlavha");
    title(s, R.errors.length > 3 ? `Xatolar va yechim (${i / 3 + 1}/${Math.ceil(R.errors.length / 3)})` : "Xatolar va yechim");
    const gap = 0.3;
    const cw = (12.3 - gap * 2) / 3;
    for (let j = 0; j < part.length; j++) {
      const e = part[j];
      const x = 0.5 + j * (cw + gap);
      const y = 1.35;
      s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x, y, w: cw, h: 1.55, fill: { color: HEX.redTint }, line: { color: HEX.redTint }, rectRadius: 0.1, objectName: `Xato ${i + j + 1}` });
      s.addImage({ data: await icon("LuCircleAlert", HEX.red), x: x + 0.25, y: y + 0.25, w: 0.38, h: 0.38 });
      s.addText(e.msg, { x: x + 0.8, y: y + 0.18, w: cw - 1.0, h: 1.25, fontSize: 13, bold: true, color: HEX.red, margin: 0, valign: "top", isTextBox: true });
      s.addText("Nima boʻldi", { x, y: 3.1, w: cw, h: 0.35, fontSize: 14, bold: true, color: C.accent1, margin: 0, isTextBox: true });
      s.addText(e.what, { x, y: 3.45, w: cw, h: 1.25, fontSize: 14, color: C.text1, margin: 0, valign: "top", isTextBox: true });
      s.addText("Nima qilish kerak", { x, y: 4.8, w: cw, h: 0.35, fontSize: 14, bold: true, color: C.accent1, margin: 0, isTextBox: true });
      s.addText(e.do, { x, y: 5.15, w: cw, h: 1.6, fontSize: 14, color: C.text1, margin: 0, valign: "top", isTextBox: true });
    }
  }

  // 8. Tekshiruv
  sec = "Oʻzingizni tekshiring";
  section(sec);
  {
    const s = slide("Boʻlim");
    s.addText("Oʻzingizni tekshiring", { placeholder: "title" });
    s.addText(`${R.quiz.length} ta savol. Har savolda bitta toʻgʻri javob. Javoblar — oʻqituvchida.`, { placeholder: "body" });
  }
  for (let i = 0; i < R.quiz.length; i += 2) {
    const part = R.quiz.slice(i, i + 2);
    const s = slide("Sarlavha");
    title(s, part.length > 1 ? `Savollar ${i + 1}–${i + part.length}` : `Savol ${i + 1}`);
    for (let j = 0; j < part.length; j++) {
      const q = shuffled(part[j], i + j);
      q.q = part[j].q;
      const x = 0.5 + j * 6.3;
      const cw = 6.0;
      s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x, y: 1.35, w: cw, h: 5.4, fill: { color: C.background2 }, line: { color: C.background2 }, rectRadius: 0.12, objectName: `Savol ${i + j + 1}` });
      s.addText(`${i + j + 1}. ${q.q}`, { x: x + 0.3, y: 1.6, w: cw - 0.6, h: 1.5, fontSize: 17, bold: true, color: C.text2, margin: 0, valign: "top", isTextBox: true });
      q.opts.forEach((o, k) => {
        const y = 3.2 + k * 0.85;
        s.addShape(pres.shapes.OVAL, { x: x + 0.3, y: y + 0.08, w: 0.45, h: 0.45, fill: { color: "FFFFFF" }, line: { color: HEX.teal, width: 1.25 } });
        s.addText("ABCD"[k], { x: x + 0.3, y: y + 0.08, w: 0.45, h: 0.45, fontSize: 14, bold: true, color: C.accent1, align: "center", valign: "middle", margin: 0, isTextBox: true });
        s.addText(o, { x: x + 0.95, y, w: cw - 1.25, h: 0.62, fontSize: 14, color: C.text1, margin: 0, valign: "middle", isTextBox: true });
      });
    }
  }

  // 9. Yakun
  {
    const s = slide("Muqova");
    s.addImage({ data: await icon("LuLifeBuoy", "FFFFFF"), x: 0.8, y: 1.2, w: 0.9, h: 0.9 });
    s.addText("Savol tugʻilsa", { x: 0.8, y: 2.4, w: 11.7, h: 1.0, fontSize: 44, bold: true, color: C.background1, margin: 0, isTextBox: true });
    const tips = R.help || [
      "Ekrandagi xato matnini oxirigacha oʻqing — unda nima qilish kerakligi yozilgan.",
      "Hujjatdagi «Xabarlar» orqali hamkasbingizga yozing.",
      "Hal boʻlmasa — Filial rahbariga murojaat qiling.",
    ];
    s.addText(
      tips.map((t, i) => ({ text: t, options: { bullet: true, breakLine: i < tips.length - 1, paraSpaceAfter: 10 } })),
      { x: 0.8, y: 3.6, w: 11, h: 2.5, fontSize: 20, color: C.background2, margin: 0, valign: "top", isTextBox: true },
    );
  }

  async function stepList(s, steps, x, y, w, h) {
    const n = steps.length;
    // Qator balandligi matn uzunligiga qarab (uzun qadam koʻproq joy oladi)
    const perLine = Math.max(20, Math.floor((w - 0.6) * 11));
    const lines = steps.map((t) => Math.max(1, Math.ceil(t.length / perLine)));
    const total = lines.reduce((a, b) => a + b, 0);
    const lineH = Math.min(0.32, (h - n * 0.18) / total);
    const fs_ = lineH < 0.25 ? 12 : n > 6 ? 13 : 14;
    let yy = y;
    for (let i = 0; i < n; i++) {
      const rh = Math.max(0.5, lines[i] * lineH + 0.18);
      s.addShape(pres.shapes.OVAL, { x, y: yy + 0.02, w: 0.42, h: 0.42, fill: { color: HEX.teal }, line: { color: HEX.teal } });
      s.addText(String(i + 1), { x, y: yy + 0.02, w: 0.42, h: 0.42, fontSize: 13, bold: true, color: "FFFFFF", align: "center", valign: "middle", margin: 0, isTextBox: true });
      s.addText(steps[i], { x: x + 0.6, y: yy, w: w - 0.6, h: rh - 0.05, fontSize: fs_, color: HEX.text, margin: 0, valign: "top", isTextBox: true });
      yy += rh;
    }
  }

  const out = path.join(dir, "..", `${R.num}-${R.slug}.pptx`);
  await pres.writeFile({ fileName: out });
  await applyTheme(out, THEME);
  console.log(out);
}

if (require.main === module) (async () => {
  for (const f of process.argv.slice(2)) await build(f);
})().catch((e) => {
  console.error(e);
  process.exit(1);
});
