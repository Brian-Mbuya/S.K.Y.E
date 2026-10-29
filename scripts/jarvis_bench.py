"""Skye against the fictional J.A.R.V.I.S. (2026-10-22, Brian: "run a comparison test to compare Skye and fictional
Jarvis … use what we currently have to close the gap").

    python scripts/jarvis_bench.py --serial 097835432F105557 [--pkg com.jarvis.app.debug] [--out FILE]

Types the lines J.A.R.V.I.S. is asked in the films and in a day like his into Skye's bar, presses Enter, and keeps what
Skye answered and how long it took, for scoring by docs/JARVIS_BENCH.md. Only safe lines: nothing that sends, buys or
deletes. Each line names the film behaviour it stands for.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
import time

import smoke
from smoke import Phone

# (what Skye is asked, the J.A.R.V.I.S. behaviour it stands for)
LINES = [
    ("good morning", "greets with the day ahead"),
    ("status", "status report on demand"),
    ("what's next", "what is next, when to leave"),
    ("am I free tomorrow at 2", "knows his schedule"),
    ("what's the weather", "the weather, unasked details"),
    ("how much money do I have", "resources at a glance"),
    ("should I go to the gym or revise", "advises between options"),
    ("what did the group say", "what came in while he was busy"),
    ("thanks", "takes thanks with grace"),
    ("how are you", "reports on itself"),
    ("who are you", "knows who it is"),
    ("I'm tired", "notices how he is and adapts"),
    ("good night", "sees him off with tomorrow"),
    ("tell me a joke", "dry wit"),
    ("are you there", "always there"),
    ("what is the capital of Kenya", "knows the world"),
]


def run(serial: str, pkg: str, out: str) -> int:
    smoke.PKG = pkg
    p = Phone(serial)
    p.clear_log()
    results = []

    def open_bar() -> bool:
        p.key("KEYCODE_BACK")
        p.key("KEYCODE_BACK")
        p.shell(f"am start -n {pkg}/com.jarvis.app.launcher.LauncherActivity")
        time.sleep(2.5)
        for _ in range(2):
            if p.tap_text(r"^GOT IT$|^Later$"):
                time.sleep(1.2)
        ok = p.tap_text(r"Search apps, or tell Skye")
        time.sleep(1.5)
        return ok

    if not open_bar():
        print("no bar on the home screen")
        return 1
    baseline = {label for label, _ in p.ui()}
    for line, stands_for in LINES:
        if not open_bar():
            continue
        p.type(line)
        time.sleep(1.2)
        typed = [label for label, _ in p.ui() if label not in baseline]
        t0 = time.time()
        p.key("KEYCODE_ENTER")
        answer = ""
        for _ in range(20):
            time.sleep(1.0)
            shown = [label for label, _ in p.ui() if label not in baseline and label not in typed and label.strip().lower() != line]
            text = " · ".join(shown)
            if text and text != answer:
                answer = text
                if len(text) > 20:
                    break
        took = round(time.time() - t0, 1)
        crashed = p.crashed(f"enter “{line}”")
        print(f"  {line[:34]:34} {took:>5}s | {answer[:160]}")
        results.append({"line": line, "stands_for": stands_for, "answer": answer, "seconds": took, "crashed": crashed})
        p.key("KEYCODE_MOVE_END")
        p.shell("input keyevent " + " ".join(["KEYCODE_DEL"] * 60))
    p.key("KEYCODE_BACK")
    p.key("KEYCODE_HOME")
    with open(out, "w", encoding="utf-8") as f:
        json.dump(results, f, ensure_ascii=False, indent=1)
    print(f"\nkept in {out}")
    return 1 if p.failures else 0


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--serial", required=True)
    ap.add_argument("--pkg", default="com.jarvis.app.debug")
    ap.add_argument("--out", default="jarvis_bench.json")
    a = ap.parse_args()
    sys.exit(run(a.serial, a.pkg, a.out))
