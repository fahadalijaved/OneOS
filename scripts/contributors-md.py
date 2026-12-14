#!/usr/bin/env python3
"""Write docs/contributors.md from the app's contributor list.

The app's About > Contributors screen reads app-android/app/src/full/assets/contributors.json; the README keeps only
the main credits and links here, so a new contributor is added once, in the JSON, and this page follows:

    python3 -I scripts/contributors-md.py          # rewrite docs/contributors.md
    python3 -I scripts/contributors-md.py --check  # exit 1 when docs/contributors.md is out of date
"""
import json
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "app-android/app/src/full/assets/contributors.json")
OUT = os.path.join(ROOT, "docs/contributors.md")


def render(people):
    lines = [
        "# Contributors",
        "",
        "Everyone whose work is in OneOS, in the order they joined. The same list is in the app under",
        "About > Contributors. Third-party libraries and their licenses are in [CREDITS.md](../CREDITS.md).",
        "",
        "This page is generated from `app-android/app/src/full/assets/contributors.json` by",
        "`scripts/contributors-md.py`: add new contributors there.",
        "",
    ]
    for p in people:
        name = p.get("name") or p["login"]
        url = p.get("url")
        who = f"**[{name}]({url})**" if url else f"**{name}**"
        login = p.get("login", "")
        if login and login != name and url and "github.com" in url:
            who += f" (@{login})"
        lines.append(f"- {who}: {p.get('description', '').strip()}")
    return "\n".join(lines) + "\n"


def main():
    with open(SRC, encoding="utf-8") as f:
        people = json.load(f)
    text = render(people)
    if "--check" in sys.argv[1:]:
        try:
            with open(OUT, encoding="utf-8") as f:
                same = f.read() == text
        except FileNotFoundError:
            same = False
        if not same:
            print("docs/contributors.md is out of date: run python3 -I scripts/contributors-md.py")
            return 1
        return 0
    with open(OUT, "w", encoding="utf-8") as f:
        f.write(text)
    print(f"wrote docs/contributors.md: {len(people)} contributors")
    return 0


if __name__ == "__main__":
    sys.exit(main())
