#!/usr/bin/env python3
"""YAI: AI yordamchi qoʻllanma indeksini yasaydi.

Manba: docs/oqitish/manba/NN-<rol>.json (oʻqitish prezentatsiyalari manbasi).
Natija: backend/src/main/resources/assistant/manual.json — har parcha bitta rol(lar)ga tegishli.
Har relizda manba yangilangach qayta ishga tushiriladi: `python3 scripts/build-assistant-manual.py`.
"""
import json
import pathlib
import re

ROOT = pathlib.Path(__file__).resolve().parent.parent
SRC = ROOT / "docs" / "oqitish" / "manba"
OUT = ROOT / "backend" / "src" / "main" / "resources" / "assistant" / "manual.json"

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


def main():
    entries = []
    for f in sorted(SRC.glob("*.json")):
        d = json.loads(f.read_text(encoding="utf-8"))
        roles = ROLES.get(d["slug"])
        if roles is None:
            raise SystemExit(f"{f.name}: noma’lum rol slug «{d['slug']}» — ROLES ga qoʻshing")
        n = 0

        def add(kind, title, text, path=None):
            nonlocal n
            n += 1
            entries.append({"id": f"{d['slug']}-{n}", "roles": roles, "kind": kind, "path": path, "title": title.strip(), "text": text.strip()})

        for p in d.get("pages", []):
            controls = "\n".join(f"- {c[0]}: {c[1]}" for c in p.get("controls", []) if len(c) >= 2)
            text = f"Menyu: {p.get('menu', '')}. {p.get('why', '')}\n{controls}"
            add("page", p.get("title", ""), text, path_of(p.get("shot")))
        for s in d.get("scenarios", []):
            steps = "\n".join(f"{i}. {x}" for i, x in enumerate(s.get("steps", []), 1))
            add("howto", s.get("title", ""), f"Natija: {s.get('goal', '')}\n{steps}", path_of(s.get("shot")))
        for e in d.get("errors", []):
            add("error", e.get("msg", ""), f"Nima boʻldi: {e.get('what', '')}\nNima qilish kerak: {e.get('do', '')}")
        for u in d.get("duties", []):
            add("duty", u.get("title", ""), u.get("text", ""))
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps({"source": "docs/oqitish/manba", "entries": entries}, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print(f"{OUT.relative_to(ROOT)}: {len(entries)} ta parcha")


if __name__ == "__main__":
    main()
