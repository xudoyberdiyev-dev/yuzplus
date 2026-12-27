#!/usr/bin/env python3
"""YAI: AI yordamchi qoʻllanma indeksini yasaydi.

Manba: docs/oqitish/manba/NN-<rol>.json (oʻqitish prezentatsiyalari manbasi).
Natija: backend/src/main/resources/assistant/manual.json — har parcha bitta rol(lar)ga tegishli.
Ruscha (YAI 2-qism): docs/oqitish/manba/ru/NN-<rol>.json — oʻzbekcha manba bilan BIR XIL tuzilma (pages/scenarios/errors/duties,
tartibi bir xil; faqat matn maydonlari tarjima) → backend/src/main/resources/assistant/manual.ru.json (id lar mos).
Boʻlimlar uzunligi oʻzbekcha bilan AYNAN teng boʻlishi shart (id lar tartib raqami boʻyicha); tarjima qilinmagan band — boʻsh sarlavha
bilan qoldiriladi va ruscha indeksga kirmaydi (server oʻzbekchasini ishlatadi).
Har relizda manba yangilangach qayta ishga tushiriladi: `python3 scripts/build-assistant-manual.py`.
"""
import json
import pathlib
import re

ROOT = pathlib.Path(__file__).resolve().parent.parent
SRC = ROOT / "docs" / "oqitish" / "manba"
OUT = ROOT / "backend" / "src" / "main" / "resources" / "assistant" / "manual.json"
SRC_RU = SRC / "ru"
OUT_RU = OUT.with_name("manual.ru.json")

# manba fayli → role.code (V9__permissions.sql)
ROLES = {
    "direktor-bosh-admin": ["DIRECTOR", "ADMIN"],
    "filial-rahbari": ["BRANCH_MANAGER"],
    "operator": ["OPERATOR"],
    "xarid": ["PURCHASER"],
    "buxgalter": ["ACCOUNTANT"],
    "kassir": ["CASHIER"],
    "ombor-mudiri": ["WAREHOUSE_MANAGER"],
    "yiguvchi": ["PICKER"],
    "markirovkachi": ["MARKER"],
    "haydovchi": ["DRIVER"],
}


def path_of(shot):
    """«@06-kassir:/cash/close» → «/cash/close»; «/orders#karta» → «/orders»."""
    if not shot:
        return None
    s = shot.split(":", 1)[1] if shot.startswith("@") and ":" in shot else shot
    s = re.split(r"[#?]", s)[0]
    return s or "/"


def collect(d, roles, menu_word="Menyu", result_word="Natija", what_word="Nima boʻldi", do_word="Nima qilish kerak"):
    """Bitta manba fayli → parchalar (id: <slug>-<tartib raqami>; ruscha faylda ham xuddi shu tartib)."""
    out = []
    n = 0

    def add(kind, title, text, path=None):
        nonlocal n
        n += 1
        out.append({"id": f"{d['slug']}-{n}", "roles": roles, "kind": kind, "path": path, "title": (title or "").strip(), "text": (text or "").strip()})

    for p in d.get("pages", []):
        controls = "\n".join(f"- {c[0]}: {c[1]}" for c in p.get("controls", []) if len(c) >= 2)
        text = f"{menu_word}: {p.get('menu', '')}. {p.get('why', '')}\n{controls}"
        add("page", p.get("title", ""), text, path_of(p.get("shot")))
    for s in d.get("scenarios", []):
        steps = "\n".join(f"{i}. {x}" for i, x in enumerate(s.get("steps", []), 1))
        add("howto", s.get("title", ""), f"{result_word}: {s.get('goal', '')}\n{steps}", path_of(s.get("shot")))
    for e in d.get("errors", []):
        add("error", e.get("msg", ""), f"{what_word}: {e.get('what', '')}\n{do_word}: {e.get('do', '')}")
    for u in d.get("duties", []):
        add("duty", u.get("title", ""), u.get("text", ""))
    return out


def ru_items(uz, ru):
    """Ruscha fayl: boʻlimlar uzunligi oʻzbekcha bilan teng (aks holda keyingi id lar suriladi); boʻsh sarlavhali band — tarjima qilinmagan (oʻtkazib yuboriladi)."""
    for key in ("pages", "scenarios", "errors", "duties"):
        if len(ru.get(key, [])) != len(uz.get(key, [])):
            raise SystemExit(
                f"ru/{uz['num']}-{uz['slug']}.json: «{key}» {len(ru.get(key, []))} ta, oʻzbekchada {len(uz.get(key, []))} ta — "
                "tartib mos emas (tarjima qilinmagan bandni boʻsh sarlavha bilan qoldiring)"
            )


def main():
    entries = []
    entries_ru = []
    for f in sorted(SRC.glob("*.json")):
        d = json.loads(f.read_text(encoding="utf-8"))
        roles = ROLES.get(d["slug"])
        if roles is None:
            raise SystemExit(f"{f.name}: noma’lum rol slug «{d['slug']}» — ROLES ga qoʻshing")
        uz = collect(d, roles)
        entries += uz
        fru = SRC_RU / f.name
        if fru.exists():
            r = json.loads(fru.read_text(encoding="utf-8"))
            if r.get("slug") != d["slug"]:
                raise SystemExit(f"ru/{f.name}: slug «{r.get('slug')}» ≠ «{d['slug']}»")
            ru_items(d, r)
            ru = collect(r, roles, "Меню", "Результат", "Что случилось", "Что делать")
            ids = {e["id"]: e for e in uz}
            for e in ru:
                base = ids[e["id"]]
                if e["title"] and e["text"]:
                    # rol, tur va sahifa yoʻli — faqat oʻzbekcha manbadan
                    entries_ru.append({**e, "roles": base["roles"], "kind": base["kind"], "path": base["path"]})
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps({"source": "docs/oqitish/manba", "entries": entries}, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    OUT_RU.write_text(json.dumps({"source": "docs/oqitish/manba/ru", "lang": "ru", "entries": entries_ru}, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print(f"{OUT.relative_to(ROOT)}: {len(entries)} ta parcha; {OUT_RU.relative_to(ROOT)}: {len(entries_ru)} ta ruscha")


if __name__ == "__main__":
    main()
