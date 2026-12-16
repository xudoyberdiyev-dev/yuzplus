/* eslint-disable */
// OQ-3: «Oʻqituvchi nusxasi» — barcha rollar tekshiruv savollarining javoblari (PDF).
// `NODE_PATH=$(npm root -g) node javoblar.cjs` → ../oqituvchi-javoblar.pdf
const fs = require("fs");
const path = require("path");
const { chromium } = require("playwright");
const { shuffled } = require("./build.cjs");

const esc = (s) => String(s).replace(/&/g, "&amp;").replace(/</g, "&lt;");
const files = fs.readdirSync(__dirname).filter((f) => /^\d\d-.*\.json$/.test(f)).sort();
let body = "";
for (const f of files) {
  const R = JSON.parse(fs.readFileSync(path.join(__dirname, f), "utf8"));
  body += `<section><h2>${esc(R.num)} · ${esc(R.role)}</h2><table><thead><tr><th>№</th><th>Savol</th><th>Javob</th><th>Izoh</th></tr></thead><tbody>`;
  R.quiz.forEach((q, i) => {
    const s = shuffled(q, i);
    body += `<tr><td class="n">${i + 1}</td><td>${esc(q.q)}</td><td class="a"><b>${"ABCD"[s.ans]}</b> — ${esc(s.opts[s.ans])}</td><td>${esc(q.why || "")}</td></tr>`;
  });
  body += "</tbody></table></section>";
}
const html = `<!doctype html><html lang="uz-Latn"><meta charset="utf-8"><style>
@page { size: A4; margin: 16mm 14mm; }
body { font-family: Inter, Arial, sans-serif; color: #1B2B29; font-size: 10.5pt; }
h1 { color: #123B38; font-size: 20pt; margin: 0 0 4pt; } .sub { color: #5B6B69; margin-bottom: 14pt; }
h2 { color: #0F766E; font-size: 13pt; margin: 16pt 0 6pt; } section { break-inside: avoid-page; }
table { width: 100%; border-collapse: collapse; } th, td { border-bottom: 1px solid #D5E3E1; padding: 5pt 6pt; text-align: left; vertical-align: top; }
th { background: #EEF5F4; color: #123B38; font-size: 9.5pt; } td.n { width: 18pt; color: #5B6B69; } td.a { width: 32%; }
</style><h1>100+ · Oʻqituvchi nusxasi</h1><div class="sub">Tekshiruv savollarining toʻgʻri javoblari — barcha rollar. Xodimlarga bermang.</div>${body}</html>`;

(async () => {
  const b = await chromium.launch();
  const p = await b.newPage();
  await p.setContent(html, { waitUntil: "load" });
  await p.pdf({ path: path.join(__dirname, "..", "oqituvchi-javoblar.pdf"), format: "A4", printBackground: true });
  await b.close();
  console.log(files.length, "rol");
})();
