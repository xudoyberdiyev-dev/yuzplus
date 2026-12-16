#!/usr/bin/env python3
"""100+ Haydovchi — dizayn artbordlarini yasash (agent dizayni uslubida)."""
import json, os, datetime

ROOT = "/home/claude/hd/project"
os.makedirs(ROOT, exist_ok=True)

I = {  # Lucide uslubidagi ikonlar (stroke 1.5)
 "truck": '<path d="M3 6h11v10H3z"/><path d="M14 9h4l3 3v4h-7"/><circle cx="7" cy="17" r="2"/><circle cx="17" cy="17" r="2"/>',
 "map": '<path d="M9 4 3 6v14l6-2 6 2 6-2V4l-6 2z"/><path d="M9 4v14M15 6v14"/>',
 "wallet": '<path d="M4 6h14a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4z"/><path d="M4 6V5a1 1 0 0 1 1-1h11"/><path d="M16 13h2"/>',
 "chat": '<path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z"/>',
 "more": '<circle cx="5" cy="12" r="1"/><circle cx="12" cy="12" r="1"/><circle cx="19" cy="12" r="1"/>',
 "phone": '<path d="M22 16.9v3a2 2 0 0 1-2.2 2 19.8 19.8 0 0 1-8.6-3.1 19.5 19.5 0 0 1-6-6A19.8 19.8 0 0 1 2.1 4.2 2 2 0 0 1 4.1 2h3a2 2 0 0 1 2 1.7c.1.9.4 1.8.7 2.7a2 2 0 0 1-.5 2.1L8 9.8a16 16 0 0 0 6 6l1.3-1.3a2 2 0 0 1 2.1-.4c.9.3 1.8.6 2.7.7a2 2 0 0 1 1.7 2z"/>',
 "nav": '<path d="m3 11 19-9-9 19-2-8z"/>',
 "check": '<circle cx="12" cy="12" r="9"/><path d="m8 12 3 3 5-6"/>',
 "tick": '<path d="m5 12 5 5 9-10"/>',
 "x": '<circle cx="12" cy="12" r="9"/><path d="m15 9-6 6M9 9l6 6"/>',
 "half": '<circle cx="12" cy="12" r="9"/><path d="M12 3v18"/>',
 "cam": '<path d="M14.5 4h-5L7 7H4a2 2 0 0 0-2 2v9a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2V9a2 2 0 0 0-2-2h-3z"/><circle cx="12" cy="13" r="3"/>',
 "box": '<path d="M21 8 12 3 3 8v8l9 5 9-5z"/><path d="M3 8l9 5 9-5M12 13v8"/>',
 "cloud": '<path d="M17.5 19H7a5 5 0 1 1 1.6-9.7A6 6 0 0 1 20 11a4 4 0 0 1-2.5 8z"/><path d="m9 14 2 2 4-4"/>',
 "cloudoff": '<path d="m2 2 20 20"/><path d="M5.8 8.3A5 5 0 0 0 7 19h10.5M20.7 16.5A4 4 0 0 0 20 11a6 6 0 0 0-8.3-5.5"/>',
 "sync": '<path d="M21 12a9 9 0 0 1-15 6.7L3 16"/><path d="M3 12a9 9 0 0 1 15-6.7L21 8"/><path d="M3 21v-5h5M21 3v5h-5"/>',
 "pen": '<path d="M12 20h9"/><path d="M16.5 3.5a2.1 2.1 0 0 1 3 3L7 19l-4 1 1-4z"/>',
 "warn": '<path d="M10.3 3.9 1.8 18a2 2 0 0 0 1.7 3h17a2 2 0 0 0 1.7-3L13.7 3.9a2 2 0 0 0-3.4 0z"/><path d="M12 9v4M12 17h.01"/>',
 "cash": '<rect x="2" y="6" width="20" height="12" rx="2"/><circle cx="12" cy="12" r="2"/><path d="M6 12h.01M18 12h.01"/>',
 "back": '<path d="m15 18-6-6 6-6"/>',
 "right": '<path d="m9 18 6-6-6-6"/>',
 "clock": '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>',
 "pin": '<path d="M12 22s7-7 7-12a7 7 0 0 0-14 0c0 5 7 12 7 12z"/><circle cx="12" cy="10" r="2.5"/>',
 "bell": '<path d="M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9"/><path d="M10.3 21a1.94 1.94 0 0 0 3.4 0"/>',
 "fuel": '<path d="M3 22V4a2 2 0 0 1 2-2h8a2 2 0 0 1 2 2v18M3 22h12M15 10h2a2 2 0 0 1 2 2v5a1.5 1.5 0 0 0 3 0V8l-3-3"/><path d="M6 6h6v5H6z"/>',
 "food": '<path d="M3 2v7a3 3 0 0 0 6 0V2M6 2v20M21 15V2a5 5 0 0 0-5 5v6h5zM18 15v7"/>',
 "plus": '<path d="M12 5v14M5 12h14"/>',
 "minus": '<path d="M5 12h14"/>',
 "history": '<path d="M3 12a9 9 0 1 0 3-6.7L3 8"/><path d="M3 3v5h5M12 7v5l4 2"/>',
 "lock": '<rect x="4" y="11" width="16" height="10" rx="2"/><path d="M8 11V7a4 4 0 0 1 8 0v4"/>',
 "globe": '<circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18"/>',
 "moon": '<path d="M21 13A9 9 0 1 1 11 3a7 7 0 0 0 10 10z"/>',
 "help": '<circle cx="12" cy="12" r="9"/><path d="M9.1 9a3 3 0 0 1 5.8 1c0 2-3 3-3 3M12 17h.01"/>',
 "out": '<path d="M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4M16 17l5-5-5-5M21 12H9"/>',
 "finger": '<path d="M12 11v4M8 13a4 4 0 0 1 8 0v3M5 12a7 7 0 0 1 14 0v2M9 20a10 10 0 0 0 1-5M15 20a12 12 0 0 0 1-3"/>',
 "send": '<path d="m22 2-7 20-4-9-9-4z"/><path d="M22 2 11 13"/>',
 "gps": '<circle cx="12" cy="12" r="3"/><path d="M12 2v3M12 19v3M2 12h3M19 12h3"/><circle cx="12" cy="12" r="7"/>',
 "list": '<path d="M8 6h13M8 12h13M8 18h13M3 6h.01M3 12h.01M3 18h.01"/>',
 "receipt": '<path d="M6 2h12v20l-3-2-3 2-3-2-3 2z"/><path d="M9 7h6M9 11h6M9 15h4"/>',
}

def ic(name, size=18, extra=""):
    return (f'<svg width="{size}" height="{size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" '
            f'stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"{extra}>{I[name]}</svg>')

HELMET = """<link rel="preconnect" href="https://fonts.googleapis.com"><link href="https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600;700&display=swap" rel="stylesheet">
<style>
body{margin:0}
svg{flex-shrink:0}
.c{background:var(--card);border:1px solid var(--ln);border-radius:14px;padding:12px 14px}
.chip{display:inline-flex;align-items:center;gap:4px;font-size:11px;font-weight:500;padding:3px 8px;border-radius:999px;white-space:nowrap}
.btn{display:flex;align-items:center;justify-content:center;gap:8px;min-height:54px;padding:0 16px;border-radius:14px;font-family:inherit;font-size:16px;font-weight:600;text-decoration:none;border:0;background:var(--pri);color:#FFFFFF;cursor:pointer;box-sizing:border-box;width:100%}
.btn2{display:flex;align-items:center;justify-content:center;gap:8px;min-height:48px;padding:0 14px;border-radius:12px;font-family:inherit;font-size:14px;font-weight:600;text-decoration:none;border:1px solid var(--ln);background:var(--card);color:var(--tx);cursor:pointer;box-sizing:border-box}
.lab{font-size:12px;color:var(--tx2)}
.big{font-size:18px;font-weight:600}
.nav a{display:flex;flex-direction:column;align-items:center;gap:3px;min-height:52px;justify-content:center;text-decoration:none;color:var(--tx2);font-size:11px;font-weight:500}
.nav a.on{color:var(--stx)}
.row{display:flex;align-items:center;gap:10px}
.sp{display:flex;align-items:center;justify-content:space-between;gap:8px}
.f{border:1px solid var(--ln);border-radius:12px;background:var(--card);padding:0 14px;min-height:52px;display:flex;align-items:center;justify-content:space-between;font-size:16px;color:var(--tx);box-sizing:border-box;font-family:inherit;width:100%}
.seg{display:grid;gap:4px;background:var(--bg);border:1px solid var(--ln);border-radius:12px;padding:4px}
.seg span{display:flex;align-items:center;justify-content:center;min-height:40px;border-radius:9px;font-size:13px;font-weight:600;color:var(--tx2)}
.seg span.on{background:var(--card);color:var(--stx);box-shadow:0 1px 2px rgba(0,0,0,.08)}
</style>"""

THEME = """class Component extends DCLogic {
  renderVals() {
    var d = this.props.dark ?? false;
    var T = d ? {bg:'#0E1716',card:'#16211F',ln:'#26332F',tx:'#E6EFED',tx2:'#A3B5B2',hd:'#0A1C1A',htx:'#E6EFED',htx2:'#93B8B3',pri:'#0F766E',acc:'#2DD4BF',soft:'#123A36',stx:'#5EEAD4',ok:'#4ADE80',okb:'#10291B',wr:'#FBBF24',wrb:'#2D2210',dn:'#F87171',dnb:'#2E1516',inf:'#7AB4FF',infb:'#14213A',map:'#13201E',road:'#22302D'} : {bg:'#F5F7F8',card:'#FFFFFF',ln:'#E2E8F0',tx:'#172B2A',tx2:'#5B6B6A',hd:'#123C3A',htx:'#FFFFFF',htx2:'#A9C7C3',pri:'#0F766E',acc:'#0D9488',soft:'#DDF5EE',stx:'#0F766E',ok:'#15803D',okb:'#F0FDF4',wr:'#B45309',wrb:'#FFFBEB',dn:'#B91C1C',dnb:'#FEF2F2',inf:'#1D4ED8',infb:'#EFF6FF',map:'#E8F0EE',road:'#FFFFFF'};
    return { vars: Object.keys(T).map(function (k) { return '--' + k + ':' + T[k]; }).join(';') };
  }
}"""

def doc(title, inner, w=390, h=844, root_extra=""):
    props = '{"dark":{"editor":"boolean","default":false,"section":"Mavzu"},"$preview":{"width":%d,"height":%d}}' % (w, h)
    return f"""<!doctype html>
<html lang="uz">
<head>
<meta charset="utf-8">
<title>{title}</title>
<script src="./support.js"></script>
</head>
<body>
<x-dc>
<helmet>
{HELMET}
</helmet>
<div style="width:{w}px;height:{h}px;box-sizing:border-box;display:flex;flex-direction:column;overflow:hidden;background:var(--bg);color:var(--tx);font-family:Inter,system-ui,Arial,sans-serif;font-variant-numeric:tabular-nums;{root_extra}{{{{vars}}}}">
{inner}
</div>
</x-dc>
<script type="text/x-dc" data-dc-script data-props='{props}'>
{THEME}
</script>
</body>
</html>
"""

def sync(state="ok"):
    if state == "ok":
        return f'<span class="chip" style="background:var(--soft);color:var(--stx)">{ic("cloud",13)}Yuborildi</span>'
    if state == "queue":
        return f'<span class="chip" style="background:var(--wrb);color:var(--wr)">{ic("cloudoff",13)}Internet yoʻq · 3 navbatda</span>'
    return f'<span class="chip" style="background:var(--infb);color:var(--inf)">{ic("sync",13)}Yuborilmoqda · 2</span>'

def header(title, sub="", back=None, right=None, state="ok"):
    brand = ('<span style="display:inline-flex;align-items:center;gap:7px"><span style="background:#0D9488;color:#FFFFFF;font-weight:600;'
             'font-size:13px;padding:3px 7px;border-radius:7px">100+</span><span style="font-size:13px;font-weight:600;color:var(--htx)">Haydovchi</span></span>')
    left = brand
    if back:
        left = (f'<a href="{back}" aria-label="Orqaga" style="display:flex;align-items:center;gap:2px;min-height:44px;color:var(--htx);'
                f'text-decoration:none;font-size:14px;font-weight:500;margin-left:-6px">{ic("back",22)}Orqaga</a>')
    r = right if right is not None else sync(state)
    s = f'<div style="font-size:12px;color:var(--htx2);margin-top:2px">{sub}</div>' if sub else ""
    return (f'<header style="background:var(--hd);padding:10px 12px 14px 16px"><div class="sp">{left}<div class="row" style="gap:4px">{r}</div></div>'
            f'<h1 style="margin:8px 0 0;font-size:20px;font-weight:600;color:var(--htx)">{title}</h1>{s}</header>')

def nav(active):
    items = [("Reys", "Reys.dc.html", "truck"), ("Xarita", "Xarita.dc.html", "map"), ("Xarajat", "Xarajat.dc.html", "wallet"),
             ("Chat", "Chat.dc.html", "chat"), ("Yana", "Yana.dc.html", "more")]
    out = []
    for label, href, icon in items:
        on = ' class="on" aria-current="page"' if label == active else ""
        out.append(f'<a href="{href}"{on}>{ic(icon,22)}<span>{label}</span></a>')
    return ('<nav class="nav" aria-label="Asosiy menyu" style="display:grid;grid-template-columns:repeat(5,minmax(0,1fr));background:var(--card);'
            f'border-top:1px solid var(--ln);padding:4px 4px 12px">{"".join(out)}</nav>')

def main(inner, gap=10, pad="12px 16px"):
    return f'<main style="flex:1;min-height:0;overflow:hidden;padding:{pad};display:flex;flex-direction:column;gap:{gap}px">{inner}</main>'

def chip(text, kind, icon=None):
    col = {"ok": ("var(--okb)", "var(--ok)"), "wr": ("var(--wrb)", "var(--wr)"), "dn": ("var(--dnb)", "var(--dn)"),
           "acc": ("var(--soft)", "var(--stx)"), "n": ("var(--bg)", "var(--tx2)"), "inf": ("var(--infb)", "var(--inf)")}[kind]
    return f'<span class="chip" style="background:{col[0]};color:{col[1]}">{ic(icon,13) if icon else ""}{text}</span>'

FILES = {}

# 01 Kirish -------------------------------------------------------------
FILES["Main.dc.html"] = doc("Kirish", f"""
<div style="background:var(--hd);padding:56px 24px 36px;display:flex;flex-direction:column;align-items:flex-start;gap:14px">
<span style="display:inline-flex;align-items:center;gap:8px"><span style="background:#0D9488;color:#FFFFFF;font-weight:700;font-size:20px;padding:6px 11px;border-radius:10px">100+</span><span style="font-size:18px;font-weight:600;color:var(--htx)">Haydovchi</span></span>
<h1 style="margin:10px 0 0;font-size:28px;font-weight:600;color:var(--htx);line-height:1.2">Xush kelibsiz</h1>
<div style="font-size:14px;color:var(--htx2);line-height:1.5">Telefon raqamingizni kiriting. Kod SMS yoki Telegram orqali keladi.</div>
</div>
{main(f'''
<label style="display:flex;flex-direction:column;gap:6px"><span class="lab">Telefon raqami</span>
<span class="f"><span style="display:flex;gap:10px"><span style="color:var(--tx2)">+998</span><span style="font-weight:500">90 123 45 67</span></span>{ic("phone",18)}</span></label>
<a href="PIN.dc.html" class="btn" style="margin-top:4px">Kod olish</a>
<div class="lab" style="text-align:center;line-height:1.5">Raqam roʻyxatda boʻlmasa — Ombor mudiri yoki Filial rahbariga murojaat qiling.</div>
<a href="PIN.dc.html" class="btn2" style="background:transparent;border:0;color:var(--stx)">Login va parol bilan kirish</a>
<div style="flex:1"></div>
<div class="seg" style="grid-template-columns:repeat(3,minmax(0,1fr))"><span class="on">Oʻzbekcha</span><span>Ўзбекча</span><span>Русский</span></div>
<div class="lab" style="text-align:center">Faqat haydovchilar uchun · v2.0</div>
''', gap=12, pad="24px 20px 20px")}
""")

# 02 PIN ----------------------------------------------------------------
keys = "".join(f'<button type="button" style="min-height:64px;border-radius:16px;border:0;background:var(--card);color:var(--tx);font-family:inherit;font-size:26px;font-weight:500;cursor:pointer">{k}</button>' for k in "123456789")
FILES["PIN.dc.html"] = doc("PIN kod", f"""
{main(f'''
<div style="display:flex;flex-direction:column;align-items:center;gap:8px;margin-top:40px">
<span style="display:inline-flex;align-items:center;gap:8px"><span style="background:#0D9488;color:#FFFFFF;font-weight:700;font-size:16px;padding:4px 9px;border-radius:9px">100+</span><span style="font-size:15px;font-weight:600">Haydovchi</span></span>
<h1 style="margin:18px 0 0;font-size:22px;font-weight:600">PIN kodni kiriting</h1>
<div class="lab">Salom, Bekzod</div>
<div class="row" style="gap:18px;margin:22px 0 6px" aria-label="2 ta raqam kiritildi">
<span style="width:16px;height:16px;border-radius:8px;background:var(--acc)"></span><span style="width:16px;height:16px;border-radius:8px;background:var(--acc)"></span><span style="width:16px;height:16px;border-radius:8px;border:2px solid var(--ln);box-sizing:border-box"></span><span style="width:16px;height:16px;border-radius:8px;border:2px solid var(--ln);box-sizing:border-box"></span>
</div></div>
<div style="flex:1"></div>
<div style="display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:10px">{keys}
<a href="Bugun.dc.html" aria-label="Barmoq izi bilan kirish" style="display:flex;align-items:center;justify-content:center;min-height:64px;border-radius:16px;color:var(--stx);text-decoration:none">{ic("finger",28)}</a>
<button type="button" style="min-height:64px;border-radius:16px;border:0;background:var(--card);color:var(--tx);font-family:inherit;font-size:26px;font-weight:500;cursor:pointer">0</button>
<button type="button" aria-label="Oʻchirish" style="display:flex;align-items:center;justify-content:center;min-height:64px;border-radius:16px;border:0;background:transparent;color:var(--tx2);cursor:pointer">{ic("back",26)}</button>
</div>
<button type="button" class="btn2" style="background:transparent;border:0;color:var(--stx)">PIN kodni unutdim</button>
''', gap=12, pad="20px 20px 24px")}
""")

# 03 Bugun (reys tayinlangan) -----------------------------------------
FILES["Bugun.dc.html"] = doc("Bugun", f"""
{header("Salom, Bekzod", "Chorshanba, 17.12.2026 · 08:05", right=sync() + f'<a href="Yana.dc.html" aria-label="Bildirishnomalar" style="display:flex;align-items:center;justify-content:center;width:44px;height:44px;color:var(--htx2)">{ic("bell",22)}</a>')}
{main(f'''
<div class="c" style="border:1.5px solid var(--acc);padding:16px">
<div class="sp"><span style="font-size:12px;font-weight:600;color:var(--stx)">Bugungi reys tayyor</span>{chip("Rejalashtirilgan","acc","clock")}</div>
<div style="font-size:22px;font-weight:600;margin-top:6px">RS-TSH-000128</div>
<div class="lab" style="margin-top:2px">Ombor: Toshkent markaziy · Mashina 01 A 123 BC</div>
<div style="display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:8px;margin:14px 0">
<div style="background:var(--bg);border-radius:10px;padding:10px"><div class="lab">Manzillar</div><div class="big">14</div></div>
<div style="background:var(--bg);border-radius:10px;padding:10px"><div class="lab">Qutilar</div><div class="big">186</div></div>
<div style="background:var(--bg);border-radius:10px;padding:10px"><div class="lab">Masofa</div><div class="big">62 km</div></div></div>
<div class="sp" style="padding:10px 0;border-top:1px dashed var(--ln)"><span class="lab">Naqd olinadigan</span><span style="font-weight:600">12 450 000</span></div>
<a href="Yuklash.dc.html" class="btn">{ic("box",20)}Yuklashni boshlash</a>
<div class="lab" style="text-align:center;margin-top:8px">Qutilarni sanab qabul qilasiz — keyin reys boshlanadi</div>
</div>
<div class="sp"><span style="font-size:14px;font-weight:600">Bu hafta</span><a href="Tarix.dc.html" style="font-size:13px;font-weight:500;color:var(--stx);text-decoration:none;min-height:36px;display:flex;align-items:center">Tarix</a></div>
<div style="display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:8px">
<div class="c" style="padding:10px 12px"><div class="lab">Reys</div><div class="big">4</div></div>
<div class="c" style="padding:10px 12px"><div class="lab">Manzil</div><div class="big">52</div></div>
<div class="c" style="padding:10px 12px"><div class="lab">Vaqtida</div><div class="big" style="color:var(--ok)">96%</div></div></div>
<div class="c row" style="background:var(--infb);border-color:transparent;color:var(--inf);font-size:13px;line-height:1.45">{ic("bell",18)}<span>Ombor mudiri: «2-rampaga yaqinlashing, yuk tayyor».</span></div>
''')}
{nav("Reys")}
""")

# 04 Yuklash ------------------------------------------------------------
def lrow(n, name, num, boxes, st):
    if st == "ok":
        right = f'<span style="display:flex;align-items:center;justify-content:center;width:48px;height:48px;border-radius:12px;background:var(--okb);color:var(--ok)" aria-label="Qabul qilindi">{ic("tick",24)}</span>'
        extra = ""
    elif st == "diff":
        right = f'<span style="display:flex;align-items:center;justify-content:center;width:48px;height:48px;border-radius:12px;background:var(--wrb);color:var(--wr)" aria-label="Farq bilan">{ic("warn",22)}</span>'
        extra = f'<div style="font-size:12px;color:var(--wr);margin-top:2px">Olindi 11 / 12 · «1 quti omborda qoldi»</div>'
    else:
        right = f'<button type="button" aria-label="Qabul qilish" style="display:flex;align-items:center;justify-content:center;width:48px;height:48px;border-radius:12px;border:1.5px solid var(--acc);background:var(--card);color:var(--stx);cursor:pointer">{ic("tick",24)}</button>'
        extra = '<button type="button" style="border:0;background:transparent;padding:0;margin-top:2px;font-family:inherit;font-size:12px;font-weight:500;color:var(--wr);cursor:pointer;min-height:24px">Farq bor</button>'
    return (f'<div class="c" style="padding:10px 12px"><div class="row"><span style="width:26px;font-weight:600;color:var(--tx2)">{n}</span>'
            f'<div style="flex:1;min-width:0"><div style="font-size:15px;font-weight:600">{name}</div><div class="lab">{num} · <b style="color:var(--tx)">{boxes} quti</b></div>{extra}</div>{right}</div></div>')
FILES["Yuklash.dc.html"] = doc("Yuklash", f"""
{header("Yuklash · 9 / 14", "Har buyurtmaning qutilarini sanang", back="Bugun.dc.html")}
<div style="padding:12px 16px 0"><div style="height:8px;background:var(--ln);border-radius:4px;overflow:hidden"><div style="width:64%;height:100%;background:var(--acc)"></div></div>
<div class="lab" style="margin-top:6px">Soni hujjatdagidek boʻlsa — ✓ bosing. Kam yoki koʻp boʻlsa — «Farq bor».</div></div>
{main(lrow(1,"Shifo-Farm","BY-TSH-001290",12,"ok") + lrow(2,"Dori-Darmon Plyus","BY-TSH-001293",8,"ok") + lrow(3,"Sogʻlom Hayot","BY-TSH-001297",12,"diff") + lrow(10,"Med Line","BY-TSH-001311",16,"wait") + lrow(11,"Oila dorixonasi","BY-TSH-001314",9,"wait") + lrow(12,"Farm Lyuks","BY-TSH-001318",14,"wait"), gap=8)}
<div style="padding:10px 16px 16px;background:var(--card);border-top:1px solid var(--ln)">
<a href="Reys.dc.html" class="btn" style="background:var(--ln);color:var(--tx2)">Reysni boshlash · 5 ta qoldi</a></div>
""")

# 05 Reys ----------------------------------------------------------------
def srow(n, name, sub, st):
    c = {"ok": chip("Yetkazildi","ok","check"), "half": chip("Qisman","wr","half"), "no": chip("Yetkazilmadi","dn","x"),
         "wait": chip("Navbatda","n","clock")}[st]
    return (f'<div class="c" style="padding:9px 12px"><div class="row"><span style="width:22px;font-weight:600;color:var(--tx2)">{n}</span>'
            f'<div style="flex:1;min-width:0"><div style="font-size:14px;font-weight:500">{name}</div><div class="lab">{sub}</div></div>{c}</div></div>')
FILES["Reys.dc.html"] = doc("Reys", f"""
{header("Reys · 5 / 14", "RS-TSH-000128 · 09:12 da boshlangan")}
{main(f'''
<div style="display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px">
<div class="c" style="padding:10px 12px"><div class="lab row" style="gap:5px">{ic("cash",14)}Qoʻldagi naqd</div><div class="big">4 850 000</div></div>
<div class="c" style="padding:10px 12px"><div class="lab">Yana olinadi</div><div class="big">7 600 000</div></div></div>
<div class="c" style="border:1.5px solid var(--acc);padding:14px">
<div class="sp"><span style="font-size:12px;font-weight:600;color:var(--stx)">Keyingi manzil · 6</span><span class="lab row" style="gap:4px">{ic("nav",14)}2,4 km · ~8 daq</span></div>
<div style="font-size:19px;font-weight:600;margin-top:4px">Med Line</div>
<div class="lab" style="margin-top:2px">Chilonzor, Bunyodkor shoh koʻch., 21 · moʻljal: «Makro» yonida</div>
<div class="row" style="gap:6px;margin:10px 0 12px">{chip("16 quti","acc","box")}{chip("Naqd 2 400 000","wr","cash")}</div>
<div style="display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px;margin-bottom:8px">
<a href="Xarita.dc.html" class="btn2">{ic("nav",18)}Yoʻl</a><button type="button" class="btn2">{ic("phone",18)}Qoʻngʻiroq</button></div>
<a href="Manzil.dc.html" class="btn">{ic("pin",20)}Yetib keldim</a></div>
<div class="sp"><span style="font-size:14px;font-weight:600">Manzillar</span><span class="lab">4 bajarildi · 1 qisman</span></div>
{srow(7,"Oila dorixonasi","9 quti · Perechisleniye","wait")}
{srow(5,"Sogʻlom Hayot","11 / 12 quti · qisman qaytdi","half")}
{srow(4,"Dori-Darmon 24","8 quti · naqd 1 250 000","ok")}
<a href="Yakun.dc.html" style="display:flex;align-items:center;justify-content:center;min-height:40px;font-size:13px;font-weight:500;color:var(--tx2);text-decoration:none">Barcha manzillar belgilangach — Reysni yakunlash</a>
''', gap=8)}
{nav("Reys")}
""")

# 06 Xarita --------------------------------------------------------------
def mpin(x, y, n, kind):
    bg = {"ok": "#15803D", "next": "#0D9488", "wait": "#5B6B6A", "no": "#B91C1C", "half": "#B45309"}[kind]
    size = 40 if kind == "next" else 28
    ring = "box-shadow:0 0 0 6px rgba(13,148,136,.25);" if kind == "next" else ""
    return (f'<span style="position:absolute;left:{x}px;top:{y}px;width:{size}px;height:{size}px;border-radius:{size}px;background:{bg};color:#FFFFFF;'
            f'display:flex;align-items:center;justify-content:center;font-size:{15 if kind=="next" else 12}px;font-weight:700;border:2px solid #FFFFFF;{ring}">{n}</span>')
FILES["Xarita.dc.html"] = doc("Xarita", f"""
{header("Xarita", "14 manzil · 5 bajarildi")}
<div style="flex:1;min-height:0;position:relative;background:var(--map);overflow:hidden">
<span style="position:absolute;left:-40px;top:180px;width:520px;height:14px;background:var(--road);transform:rotate(-14deg)"></span>
<span style="position:absolute;left:150px;top:-40px;width:12px;height:600px;background:var(--road);transform:rotate(18deg)"></span>
<span style="position:absolute;left:-30px;top:360px;width:500px;height:10px;background:var(--road);transform:rotate(9deg)"></span>
<span style="position:absolute;left:280px;top:40px;width:9px;height:420px;background:var(--road);transform:rotate(-6deg)"></span>
<span style="position:absolute;left:20px;top:60px;width:110px;height:80px;border-radius:14px;background:var(--okb);opacity:.8"></span>
<svg width="390" height="480" style="position:absolute;left:0;top:0" aria-hidden="true"><path d="M70 350 L120 300 L175 255 L215 205 L262 168 L300 120 L210 84" fill="none" stroke="#0D9488" stroke-width="4" stroke-dasharray="2 8" stroke-linecap="round"/></svg>
{mpin(56,336,1,"ok")}{mpin(106,286,2,"ok")}{mpin(160,240,3,"ok")}{mpin(200,190,4,"ok")}{mpin(248,152,5,"half")}{mpin(284,100,6,"next")}{mpin(196,70,7,"wait")}{mpin(330,200,8,"wait")}{mpin(250,320,9,"wait")}{mpin(70,200,"✕","no")}
<span style="position:absolute;left:236px;top:214px;width:18px;height:18px;border-radius:9px;background:#1D4ED8;border:3px solid #FFFFFF;box-shadow:0 0 0 8px rgba(29,78,216,.18)" aria-label="Siz shu yerdasiz"></span>
<button type="button" aria-label="Joylashuvimga qaytish" style="position:absolute;right:14px;top:14px;width:44px;height:44px;border-radius:12px;border:1px solid var(--ln);background:var(--card);color:var(--tx);display:flex;align-items:center;justify-content:center">{ic("gps",22)}</button>
<button type="button" aria-label="Roʻyxat" style="position:absolute;right:14px;top:66px;width:44px;height:44px;border-radius:12px;border:1px solid var(--ln);background:var(--card);color:var(--tx);display:flex;align-items:center;justify-content:center">{ic("list",22)}</button>
<div style="position:absolute;left:12px;right:12px;bottom:12px;background:var(--card);border-radius:18px;padding:14px;box-shadow:0 8px 24px rgba(0,0,0,.14)">
<div class="sp"><span style="font-size:12px;font-weight:600;color:var(--stx)">Keyingi · 6</span><span class="lab">2,4 km · ~8 daq</span></div>
<div style="font-size:17px;font-weight:600;margin-top:2px">Med Line</div>
<div class="lab" style="margin:2px 0 12px">Bunyodkor shoh koʻch., 21 · 16 quti · Naqd 2 400 000</div>
<div style="display:grid;grid-template-columns:1fr 1fr;gap:8px"><button type="button" class="btn2">{ic("nav",18)}Navigatorda ochish</button><a href="Manzil.dc.html" class="btn" style="min-height:48px;font-size:15px">Yetib keldim</a></div></div>
</div>
{nav("Xarita")}
""")

# 07 Manzil --------------------------------------------------------------
def step(n, title, body, state=""):
    badge = (f'<span style="width:26px;height:26px;border-radius:13px;background:var(--okb);color:var(--ok);display:flex;align-items:center;justify-content:center">{ic("tick",16)}</span>'
             if state == "ok" else f'<span style="width:26px;height:26px;border-radius:13px;background:var(--soft);color:var(--stx);display:flex;align-items:center;justify-content:center;font-size:13px;font-weight:700">{n}</span>')
    return f'<div class="c" style="padding:12px"><div class="row" style="margin-bottom:8px">{badge}<span style="font-size:15px;font-weight:600;flex:1">{title}</span></div>{body}</div>'
FILES["Manzil.dc.html"] = doc("Manzil", f"""
{header("Med Line", "6 / 14 · BY-TSH-001311 · Bunyodkor shoh koʻch., 21", back="Reys.dc.html", right=f'<button type="button" aria-label="Qoʻngʻiroq" style="display:flex;align-items:center;justify-content:center;width:44px;height:44px;border-radius:12px;border:0;background:rgba(255,255,255,.12);color:var(--htx)">{ic("phone",20)}</button>')}
{main(
 step(1,"Tovar", f'<div class="sp"><span class="lab">16 quti · 7 pozitsiya</span><button type="button" style="border:0;background:transparent;color:var(--stx);font-family:inherit;font-size:13px;font-weight:600;min-height:36px;display:flex;align-items:center;gap:2px;cursor:pointer">Tarkibi{ic("right",16)}</button></div>', "ok") +
 step(2,"Tovar rasmi", f'<div class="row" style="gap:8px"><span style="width:64px;height:64px;border-radius:10px;background:var(--map);display:flex;align-items:center;justify-content:center;color:var(--tx2)">{ic("box",22)}</span><span style="width:64px;height:64px;border-radius:10px;background:var(--map);display:flex;align-items:center;justify-content:center;color:var(--tx2)">{ic("box",22)}</span><button type="button" aria-label="Rasm qoʻshish" style="width:64px;height:64px;border-radius:10px;border:1.5px dashed var(--acc);background:transparent;color:var(--stx);display:flex;align-items:center;justify-content:center">{ic("cam",22)}</button><span class="lab" style="flex:1">2 ta rasm · kamida 1 ta majburiy</span></div>', "ok") +
 step(3,"Toʻlov", f'<a href="Tolov.dc.html" class="sp" style="text-decoration:none;color:var(--tx);background:var(--bg);border-radius:10px;padding:10px 12px;min-height:44px;box-sizing:border-box"><span><span class="lab">Naqd olinadi</span><br><b style="font-size:17px">2 400 000</b></span><span style="display:flex;align-items:center;gap:2px;color:var(--stx);font-size:14px;font-weight:600">Kiritish{ic("right",18)}</span></a>') +
 step(4,"Mijoz imzosi", f'<div class="sp"><span class="lab">Ixtiyoriy — mijoz ekranga barmogʻi bilan imzo qoʻyadi</span><button type="button" class="btn2" style="min-height:40px;flex:none">{ic("pen",16)}Imzo</button></div>'),
 gap=8)}
<div style="padding:10px 16px 16px;background:var(--card);border-top:1px solid var(--ln);display:flex;flex-direction:column;gap:8px">
<a href="Reys.dc.html" class="btn">{ic("check",20)}Yetkazildi</a>
<div style="display:grid;grid-template-columns:1fr 1fr;gap:8px"><a href="Qisman.dc.html" class="btn2" style="color:var(--wr)">{ic("half",18)}Qisman</a><a href="Qisman.dc.html" class="btn2" style="color:var(--dn)">{ic("x",18)}Yetkazilmadi</a></div></div>
""")

# 08 To'lov --------------------------------------------------------------
FILES["Tolov.dc.html"] = doc("Toʻlov", f"""
{header("Toʻlov", "Med Line · buyurtma 2 400 000 · naqd", back="Manzil.dc.html")}
{main(f'''
<div class="lab">Mijoz qancha toʻlayapti?</div>
<div class="seg" style="grid-template-columns:repeat(3,minmax(0,1fr))"><span class="on">Toʻliq</span><span>Qisman</span><span>Qarzga</span></div>
<div class="lab" style="margin-top:4px">Qanday toʻlayapti?</div>
<div class="seg" style="grid-template-columns:repeat(3,minmax(0,1fr))"><span>Naqd</span><span>Online</span><span class="on">Aralash</span></div>
<label style="display:flex;flex-direction:column;gap:6px;margin-top:4px"><span class="lab">Naqd summa</span><span class="f" style="font-size:22px;font-weight:600">1 400 000<span class="lab" style="font-size:13px">soʻm</span></span></label>
<label style="display:flex;flex-direction:column;gap:6px"><span class="lab">Online summa</span><span class="f" style="font-size:22px;font-weight:600">1 000 000<span class="lab" style="font-size:13px">soʻm</span></span></label>
<div class="row" style="gap:6px;flex-wrap:wrap">{chip("Karta","n")}{chip("Click","acc","check")}{chip("Payme","n")}{chip("Bank","n")}</div>
<button type="button" class="btn2" style="border-style:dashed;color:var(--stx)">{ic("cam",18)}Chek rasmi (tavsiya etiladi)</button>
<div class="c" style="background:var(--bg);display:flex;flex-direction:column;gap:6px;font-size:14px">
<div class="sp"><span>Kassirga naqd</span><b>1 400 000</b></div>
<div class="sp"><span>Online · tasdiq kutadi</span><b>1 000 000</b></div>
<div class="sp"><span>Mijoz qarziga</span><b>0</b></div></div>
<div style="flex:1"></div>
<a href="Manzil.dc.html" class="btn">Saqlash</a>
''', gap=8)}
""")

# 09 Qisman --------------------------------------------------------------
def qline(name, sub, back):
    return (f'<div class="c" style="padding:10px 12px"><div class="row"><div style="flex:1;min-width:0"><div style="font-size:14px;font-weight:600">{name}</div><div class="lab">{sub}</div></div>'
            f'<div class="row" style="gap:6px"><button type="button" aria-label="Kamaytirish" style="width:40px;height:40px;border-radius:10px;border:1px solid var(--ln);background:var(--card);color:var(--tx);display:flex;align-items:center;justify-content:center">{ic("minus",18)}</button>'
            f'<span style="width:34px;text-align:center;font-size:17px;font-weight:600">{back}</span>'
            f'<button type="button" aria-label="Koʻpaytirish" style="width:40px;height:40px;border-radius:10px;border:1px solid var(--ln);background:var(--card);color:var(--tx);display:flex;align-items:center;justify-content:center">{ic("plus",18)}</button></div></div></div>')
FILES["Qisman.dc.html"] = doc("Qisman yetkazish", f"""
{header("Qisman yetkazish", "Med Line · mijoz olmagan miqdorni kiriting", back="Manzil.dc.html")}
{main(f'''
<div class="seg" style="grid-template-columns:repeat(2,minmax(0,1fr))"><span class="on">Qisman</span><span>Yetkazilmadi</span></div>
<div class="sp" style="margin-top:4px"><span class="lab">Qaytadigan miqdor</span><span class="lab">qaytdi</span></div>
{qline("Paratsetamol 500 mg №20","40 dona × 2 400","10")}
{qline("Amoksitsillin 500 mg №16","20 dona × 18 500","0")}
{qline("Seftriakson 1 g","30 dona × 9 800","5")}
<div class="lab" style="margin-top:4px">Sabab</div>
<div class="row" style="gap:6px;flex-wrap:wrap">{chip("Mijoz kamroq soʻradi","acc","check")}{chip("Muddati yaqin","n")}{chip("Shikastlangan","n")}{chip("Boshqa","n")}</div>
<div class="c" style="background:var(--bg)"><div class="sp"><span>Mijoz toʻlaydi (taxminiy)</span><b style="font-size:17px">2 327 000</b></div><div class="lab" style="margin-top:4px">Qaytgan qism omborga karantinga qaytadi. Aniq summani tizim hisoblaydi.</div></div>
<div style="flex:1"></div>
<a href="Reys.dc.html" class="btn" style="background:var(--wr)">Qisman yetkazildi deb belgilash</a>
''', gap=8)}
""")

# 10 Yakun ---------------------------------------------------------------
FILES["Yakun.dc.html"] = doc("Reys yakuni", f"""
{header("Reys yakunlandi", "RS-TSH-000128 · 09:12 – 16:48", back="Reys.dc.html")}
{main(f'''
<div style="display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:8px">
<div class="c" style="padding:10px;text-align:center"><div class="big" style="color:var(--ok)">12</div><div class="lab">yetkazildi</div></div>
<div class="c" style="padding:10px;text-align:center"><div class="big" style="color:var(--wr)">1</div><div class="lab">qisman</div></div>
<div class="c" style="padding:10px;text-align:center"><div class="big" style="color:var(--dn)">1</div><div class="lab">yetkazilmadi</div></div></div>
<div class="c" style="display:flex;flex-direction:column;gap:7px;font-size:14px">
<div class="row" style="font-size:15px;font-weight:600">{ic("cash",18)}Kassirga topshirish</div>
<div class="sp"><span class="lab" style="font-size:14px">Olinishi kerak edi</span><span>12 450 000</span></div>
<div class="sp"><span class="lab" style="font-size:14px">Online (tasdiq kutmoqda)</span><span>1 000 000</span></div>
<div class="sp"><span class="lab" style="font-size:14px">Mijozlar qarziga</span><span>650 000</span></div>
<div class="sp"><span class="lab" style="font-size:14px">Yoʻl xarajati (naqddan)</span><span>− 150 000</span></div>
<div class="sp" style="border-top:1px dashed var(--ln);padding-top:8px"><b>Topshirasiz</b><b style="font-size:20px;color:var(--stx)">10 650 000</b></div></div>
<div class="c" style="display:flex;flex-direction:column;gap:6px;font-size:14px">
<div class="row" style="font-size:15px;font-weight:600">{ic("box",18)}Omborga qaytadi</div>
<div class="sp"><span>Sogʻlom Hayot · qisman</span><span class="lab">15 dona</span></div>
<div class="sp"><span>Farm Lyuks · butun buyurtma</span><span class="lab">14 quti</span></div></div>
<div class="c" style="display:flex;flex-direction:column;gap:8px">
<div class="sp"><span class="row" style="gap:8px;font-size:14px">{ic("box",18)}Ombor mudiri tovarni</span>{chip("Kutilmoqda","wr","clock")}</div>
<div class="sp"><span class="row" style="gap:8px;font-size:14px">{ic("cash",18)}Kassir naqdni</span>{chip("Qabul qildi","ok","check")}</div></div>
<div style="flex:1"></div>
<a href="Bugun.dc.html" class="btn">Bosh sahifaga</a>
''', gap=8)}
""")

# 11 Xarajat -------------------------------------------------------------
def xrow(icon, title, sub, amount, st):
    return (f'<div class="c" style="padding:10px 12px"><div class="row"><span style="width:40px;height:40px;border-radius:10px;background:var(--soft);color:var(--stx);display:flex;align-items:center;justify-content:center">{ic(icon,20)}</span>'
            f'<div style="flex:1;min-width:0"><div style="font-size:14px;font-weight:600">{title}</div><div class="lab">{sub}</div></div>'
            f'<div style="text-align:right"><div style="font-weight:600">{amount}</div>{st}</div></div></div>')
FILES["Xarajat.dc.html"] = doc("Yoʻl xarajatlari", f"""
{header("Yoʻl xarajatlari", "RS-TSH-000128")}
{main(f'''
<div class="c" style="padding:14px"><div class="sp"><span class="lab">Avans qoldigʻi</span><span class="lab">berilgan 500 000</span></div>
<div style="font-size:26px;font-weight:700;margin-top:2px">315 000</div>
<div style="height:8px;background:var(--ln);border-radius:4px;overflow:hidden;margin-top:8px"><div style="width:63%;height:100%;background:var(--acc)"></div></div></div>
<a href="Xarajat.dc.html" class="btn">{ic("plus",20)}Xarajat qoʻshish</a>
<div class="lab" style="line-height:1.45">Xarajatni darhol yozing. Yoqilgʻi uchun chek rasmi majburiy — Kassir naqdni qabul qilganda koʻrib tasdiqlaydi.</div>
{xrow("fuel","Yoqilgʻi · 30 l","Avansdan · chek ✓","150 000",chip("Tasdiqlangan","ok","check"))}
{xrow("food","Ovqatlanish","Avansdan","35 000",chip("Tasdiq kutilmoqda","wr","clock"))}
{xrow("receipt","Parkovka","Yigʻilgan naqddan","15 000",chip("Tasdiq kutilmoqda","wr","clock"))}
''', gap=8)}
{nav("Xarajat")}
""")

# 12 Chat ----------------------------------------------------------------
def msg(text, time, me=False):
    if me:
        return f'<div style="align-self:flex-end;max-width:78%;background:var(--pri);color:#FFFFFF;border-radius:16px 16px 4px 16px;padding:9px 12px;font-size:14px;line-height:1.45">{text}<div style="font-size:11px;opacity:.75;text-align:right;margin-top:2px">{time} ✓✓</div></div>'
    return f'<div style="align-self:flex-start;max-width:78%;background:var(--card);border:1px solid var(--ln);border-radius:16px 16px 16px 4px;padding:9px 12px;font-size:14px;line-height:1.45">{text}<div class="lab" style="font-size:11px;text-align:right;margin-top:2px">{time}</div></div>'
FILES["Chat.dc.html"] = doc("Chat", f"""
{header("Karimov Aziz", "Ombor mudiri · onlayn", back="Reys.dc.html")}
{main(msg("Bekzod, Med Line da 16 quti, 2 tasi sovutkichda. Ehtiyot boʻling.","10:42") + msg("Tushunarli, sovutkich sumkasini oldim.","10:44",True) + msg("Sogʻlom Hayot 1 qutini qaytardi, karantinga olib keling.","13:05") + msg("Xoʻp, yakunda topshiraman.","13:06",True) + '<div style="flex:1"></div>', gap=8)}
<div style="padding:8px 12px 10px;background:var(--card);border-top:1px solid var(--ln);display:flex;gap:8px;align-items:center">
<button type="button" aria-label="Rasm yuborish" style="width:44px;height:44px;border-radius:12px;border:0;background:transparent;color:var(--tx2);display:flex;align-items:center;justify-content:center">{ic("cam",22)}</button>
<span class="f" style="min-height:44px;color:var(--tx2);font-size:14px">Xabar yozing…</span>
<button type="button" aria-label="Yuborish" style="width:44px;height:44px;border-radius:12px;border:0;background:var(--pri);color:#FFFFFF;display:flex;align-items:center;justify-content:center;flex:none">{ic("send",20)}</button></div>
{nav("Chat")}
""")

# 13 Yana ---------------------------------------------------------------
def mrow(icon, title, right="", href=None, color="var(--tx)"):
    inner = f'<span style="color:var(--tx2);display:flex">{ic(icon,20)}</span><span style="flex:1;font-size:15px;color:{color}">{title}</span>{right}<span style="color:var(--tx2);display:flex">{ic("right",18)}</span>'
    st = "display:flex;align-items:center;gap:12px;min-height:52px;padding:0 14px;text-decoration:none;border-bottom:1px solid var(--ln)"
    return f'<a href="{href}" style="{st}">{inner}</a>' if href else f'<button type="button" style="{st};width:100%;border-left:0;border-right:0;border-top:0;background:transparent;font-family:inherit;text-align:left;cursor:pointer">{inner}</button>'
FILES["Yana.dc.html"] = doc("Yana", f"""
{header("Yana")}
{main(f'''
<div class="c row" style="padding:14px"><span style="width:52px;height:52px;border-radius:26px;background:var(--soft);color:var(--stx);display:flex;align-items:center;justify-content:center;font-size:18px;font-weight:700">BR</span>
<div style="flex:1"><div style="font-size:16px;font-weight:600">Rahimov Bekzod</div><div class="lab">+998 90 123 45 67 · Toshkent filiali</div><div class="lab">Mashina: 01 A 123 BC · Damas</div></div></div>
<div class="c" style="padding:0;overflow:hidden">
{mrow("history","Reyslar tarixi",href="Tarix.dc.html")}
{mrow("cloud","Yuborish navbati",chip("0 ta","ok"))}
{mrow("lock","PIN kodni oʻzgartirish")}
{mrow("finger","Barmoq izi bilan kirish",chip("Yoqilgan","acc"))}
{mrow("globe","Til",'<span class="lab">Oʻzbekcha</span>')}
{mrow("moon","Tungi rejim",'<span class="lab">Avtomatik</span>')}
{mrow("help","Yordam · Telegram")}
</div>
<div class="c" style="padding:0;overflow:hidden">{mrow("out","Chiqish",color="var(--dn)")}</div>
<div class="lab" style="text-align:center">100+ Haydovchi · v2.0</div>
''', gap=10)}
{nav("Yana")}
""")

# 14 Tarix ---------------------------------------------------------------
def trow(date, num, stats, total, st):
    return (f'<div class="c"><div class="sp"><span style="font-size:14px;font-weight:600">{date}</span>{st}</div>'
            f'<div class="lab" style="margin-top:2px">{num}</div><div class="sp" style="margin-top:8px"><span class="lab">{stats}</span><b>{total}</b></div></div>')
FILES["Tarix.dc.html"] = doc("Reyslar tarixi", f"""
{header("Reyslar tarixi", "Dekabr 2026", back="Yana.dc.html")}
{main(f'''
<div style="display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:8px">
<div class="c" style="padding:10px 12px"><div class="lab">Reys</div><div class="big">11</div></div>
<div class="c" style="padding:10px 12px"><div class="lab">Manzil</div><div class="big">146</div></div>
<div class="c" style="padding:10px 12px"><div class="lab">Topshirildi</div><div class="big" style="font-size:15px">128,4 mln</div></div></div>
{trow("Seshanba, 16.12","RS-TSH-000121 · 08:55 – 17:20","13 manzil · 12 ✓ · 1 qisman","11 900 000",chip("Topshirildi","ok","check"))}
{trow("Dushanba, 15.12","RS-TSH-000117 · 09:10 – 16:05","12 manzil · 12 ✓","10 250 000",chip("Topshirildi","ok","check"))}
{trow("Shanba, 13.12","RS-TSH-000110 · 09:00 – 14:40","9 manzil · 8 ✓ · 1 ✕","7 600 000",chip("Topshirildi","ok","check"))}
{trow("Juma, 12.12","RS-TSH-000106 · 08:40 – 18:15","15 manzil · 15 ✓","14 300 000",chip("Topshirildi","ok","check"))}
''', gap=8)}
{nav("Yana")}
""")

# 15 Holatlar -------------------------------------------------------------
def st_card(title, icon, color, bg, head, text, btn=None, extra=""):
    b = f'<button type="button" class="btn" style="min-height:48px;font-size:15px">{btn}</button>' if btn else ""
    return (f'<div style="background:var(--card);border:1px solid var(--ln);border-radius:18px;padding:18px;display:flex;flex-direction:column;gap:10px">'
            f'<div class="lab" style="font-weight:600;text-transform:uppercase;letter-spacing:.05em">{title}</div>'
            f'<span style="width:56px;height:56px;border-radius:16px;background:{bg};color:{color};display:flex;align-items:center;justify-content:center">{ic(icon,28)}</span>'
            f'<div style="font-size:17px;font-weight:600">{head}</div><div style="font-size:14px;color:var(--tx2);line-height:1.5">{text}</div>{extra}{b}</div>')
cards = [
 st_card("Reys yoʻq","truck","var(--tx2)","var(--bg)","Hozir faol reys yoʻq","Ombor mudiri reys tuzganda telefoningizga bildirishnoma keladi."),
 st_card("Internet uzildi","cloudoff","var(--wr)","var(--wrb)","Internet yoʻq — ish davom etadi","Belgilaganlaringiz telefonda saqlandi: 3 ta amal navbatda. Internet paydo boʻlishi bilan oʻzi yuboriladi.", extra=sync("queue")),
 st_card("Yuborilmoqda","sync","var(--inf)","var(--infb)","Navbat yuborilmoqda","2 ta amal serverga ketmoqda. Ilovani yopmang.", extra=sync("send")),
 st_card("Server qabul qilmadi","warn","var(--dn)","var(--dnb)","1 ta amal qabul qilinmadi","«Med Line» toʻlovi: summa buyurtmadan koʻp. Toʻlovni tekshirib qayta saqlang yoki Ombor mudiriga yozing.", btn="Toʻlovni ochish"),
 st_card("Kameraga ruxsat yoʻq","cam","var(--wr)","var(--wrb)","Rasm olish uchun ruxsat kerak","Telefon sozlamalarida «100+ Haydovchi» ga kameradan foydalanishga ruxsat bering.", btn="Sozlamalarni ochish"),
 st_card("Eslatma (yangi)","bell","var(--stx)","var(--soft)","Med Line yonidasiz — yetkazdingizmi?","Apteka yonida (100 m) 5 daqiqadan koʻp turib, hech narsa belgilanmasa telefonga shu eslatma chiqadi.", btn="Manzilni ochish"),
 st_card("Yuklanmoqda","clock","var(--stx)","var(--soft)","Reys yuklanmoqda…", '<span style="display:block;height:12px;width:80%;background:var(--ln);border-radius:6px;margin:4px 0"></span><span style="display:block;height:12px;width:60%;background:var(--ln);border-radius:6px"></span>'),
]
FILES["Holatlar.dc.html"] = doc("Holatlar", f"""
<div style="padding:28px 32px;display:flex;flex-direction:column;gap:18px;flex:1">
<div><div style="font-size:22px;font-weight:600">Maxsus holatlar</div><div class="lab" style="font-size:14px;margin-top:4px">Har holatda: nima boʻldi + nima qilish kerak. Holat doim ikonka, soʻz va rang bilan.</div></div>
<div style="display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:16px">{"".join(cards)}</div></div>
""", w=1340, h=980, root_extra="")

# Tungi variantlar --------------------------------------------------------
TUN = ["Main", "Bugun", "Yuklash", "Reys", "Xarita", "Manzil", "Tolov", "Yakun", "Xarajat", "Yana"]
for name in TUN:
    FILES[f"{name}-tun.dc.html"] = f"""<!doctype html>
<html lang="uz">
<head>
<meta charset="utf-8">
<title>{name} — tungi</title>
<script src="./support.js"></script>
</head>
<body>
<x-dc>
<helmet>
<link rel="preconnect" href="https://fonts.googleapis.com"><link href="https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600;700&display=swap" rel="stylesheet">
<style>
body{{margin:0}}
</style>
</helmet>
<div style="width:390px;height:844px">
<dc-import name="{name}" dark="{{{{ true }}}}" hint-size="390px,844px"></dc-import>
</div>
</x-dc>
<script type="text/x-dc" data-dc-script data-props='{{"$preview":{{"width":390,"height":844}}}}'>
class Component extends DCLogic {{
  renderVals() {{ return {{}}; }}
}}
</script>
</body>
</html>
"""

# canvas.json --------------------------------------------------------------
ORDER1 = [("Main.dc.html","01 Kirish"),("PIN.dc.html","02 PIN kod"),("Bugun.dc.html","03 Bugun — reys tayyor"),("Yuklash.dc.html","04 Yuklash (qutilarni sanash)"),
          ("Reys.dc.html","05 Reys"),("Xarita.dc.html","06 Xarita"),("Manzil.dc.html","07 Manzil (yetkazish)")]
ORDER2 = [("Tolov.dc.html","08 Toʻlov"),("Qisman.dc.html","09 Qisman / yetkazilmadi"),("Yakun.dc.html","10 Reys yakuni"),("Xarajat.dc.html","11 Yoʻl xarajatlari"),
          ("Chat.dc.html","12 Chat"),("Yana.dc.html","13 Yana (profil)"),("Tarix.dc.html","14 Reyslar tarixi")]
boards, order = {}, []
for row, items in enumerate([ORDER1, ORDER2]):
    for i, (f, t) in enumerate(items):
        boards[f] = {"x": i * 470, "y": row * 1244, "w": 390, "h": 844, "title": t, "page": "kun", "is_interactive": True}
        order.append(f)
boards["Holatlar.dc.html"] = {"x": 0, "y": 2488, "w": 1340, "h": 980, "title": "15 Holatlar: reys yoʻq, internet, xato, ruxsat, eslatma, yuklanish", "page": "kun"}
order.append("Holatlar.dc.html")
for i, name in enumerate(TUN):
    boards[f"{name}-tun.dc.html"] = {"x": (i % 5) * 470, "y": (i // 5) * 1244, "w": 390, "h": 844, "title": f"{name} — tungi", "page": "tun"}
    order.append(f"{name}-tun.dc.html")
canvas = {
 "v": 3, "createdOnFiles": {"v": 1, "at": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")},
 "title": "100+ Haydovchi — to'liq dizayn", "launch": {"view": "canvas", "page": "kun"},
 "pages": [{"id": "kun", "name": "Haydovchi — kunduzgi"}, {"id": "tun", "name": "Haydovchi — tungi"}],
 "boards": boards, "order": order,
 "notes": {
  "t1": {"x": 0, "y": -280, "text": "Kirishdan yetkazishgacha", "kind": "title1", "maxW": 3210, "page": "kun"},
  "t2": {"x": 0, "y": 964, "text": "Toʻlov, yakun, xarajat, chat", "kind": "title1", "maxW": 3210, "page": "kun"},
  "t3": {"x": 0, "y": 2208, "text": "Maxsus holatlar", "kind": "title1", "maxW": 1340, "page": "kun"},
  "t4": {"x": 0, "y": -280, "text": "Haydovchi — tungi rejim", "kind": "title1", "maxW": 2270, "page": "tun"},
  "s1": {"x": 3400, "y": 0, "w": 320, "fill": "teal", "page": "kun",
         "text": "Hozirgi ilovadagi muammolar → yechim:\n1. «Oflayn» yozuvi internet bor paytda ham chalkashtirardi → holat doim aniq: Yuborildi / Navbatda / Internet yoʻq.\n2. Manzil ekrani uzun edi → 4 qadam: tovar, rasm, toʻlov, imzo; pastda 3 ta katta tugma.\n3. Kirish: login+parol → telefon + kod, keyin PIN yoki barmoq izi.\n4. Xarita yoʻq edi → marshrut xaritada, «Navigatorda ochish».\n5. Qoʻldagi naqd va topshiriladigan summa doim koʻrinadi."},
  "s2": {"x": 3400, "y": 560, "w": 320, "fill": "orange", "page": "kun",
         "text": "Play rejimida bosib oʻtish mumkin: Kirish → PIN → Bugun → Yuklash → Reys → Manzil → Toʻlov. Har ekranda «Tweaks» → dark: tungi rejim."}
 },
 "designSystems": []
}
with open(os.path.join(ROOT, "canvas.json"), "w") as fh:
    json.dump(canvas, fh, ensure_ascii=False, indent=1)
for name, content in FILES.items():
    with open(os.path.join(ROOT, name), "w") as fh:
        fh.write(content)
print(len(FILES), "fayl;", sum(len(c) for c in FILES.values()) // 1000, "KB")
