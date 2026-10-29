"""Roadmap M1's gate, on a real phone (2026-10-22): a line Skye read, answered on the screen, lands in labels.json.

The test copy (com.jarvis.app.debug, beside the installed release) is driven, never the release:

    python scripts/label_gate.py --serial 097835432F105557

It plants synthetic lines through the debug build's SIM receiver, has the phone's model read them (op read), opens
the launcher's TODAY page, unfolds "Skye read N lines today", and:
  - holds one line, says NOT NOW: it must still be waiting (no answer is no label);
  - holds a line the model did not read as a question, taps Wrong → "A question to me": labels.json must hold
    outcome wrong, correct "ask", and the context the model saw (the line before, the choices, prompt, model).
Exit code 1 when any of that is not so. The model file must already be in the test copy's files/models.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
import time

import smoke
from smoke import Phone

PKG = "com.jarvis.app.debug"
smoke.PKG = PKG

CHAT = "COSC 4th yrs"
# Synthetic lines (never his): the first gives the second its "line before".
LINES = [
    ("Otieno", "Report ya 434 iko tayari, nimeimaliza leo"),
    ("Otieno", "Brian ulituma ile report kwa lecturer ama nitume mimi"),
    ("Achieng", "Ile pdf ya 451 mtu ako nayo"),
]


def sim(p: Phone, *args: str) -> None:
    p.shell("am broadcast -a com.jarvis.app.debug.SIM -p " + PKG + " " + " ".join(args))


def book(p: Phone) -> dict:
    raw = p.adb("exec-out", "run-as", PKG, "cat", "files/labels.json")
    try:
        return json.loads(raw)
    except json.JSONDecodeError:
        return {"pending": [], "labels": []}


def long_press(p: Phone, box: tuple[int, int, int, int]) -> None:
    a, b, c, d = box
    x, y = (a + c) // 2, (b + d) // 2
    p.shell(f"input swipe {x} {y} {x} {y} 900")


def find(p: Phone, pattern: str, scrolls: int = 8) -> tuple[int, int, int, int] | None:
    for _ in range(scrolls):
        for label, box in p.ui():
            if re.search(pattern, label, re.I):
                return box
        p.shell("input swipe 540 1800 540 1000 400")
        time.sleep(1.2)
    return None


def front(p: Phone) -> None:
    """The test copy's launcher, with its first-run sheet and an update offer put aside."""
    p.shell(f"am start -n {PKG}/com.jarvis.app.launcher.LauncherActivity")
    time.sleep(3)
    for _ in range(2):
        if p.tap_text(r"^GOT IT$|^Later$"):
            time.sleep(1.2)


def run(serial: str, plant: bool = True) -> int:
    p = Phone(serial)
    p.clear_log()
    front(p)
    for sender, text in LINES if plant else []:
        sim(p, "--es op message", f"--es title '{sender}'", f"--es convo '{CHAT}'", f"--es sender {sender}", "--ez group true", f"--es text '{text}'")
        time.sleep(1.5)
    # The phone's model reads each line the rules left unplaced, newest first.
    for _ in range(len(LINES) if plant else 0):
        p.adb("logcat", "-c")
        sim(p, "--es op read")
        said = ""
        for _ in range(60):
            time.sleep(2)
            said = next((l for l in p.adb("logcat", "-d", "-s", "jarvis.sim").splitlines() if "read →" in l), "")
            if said:
                break
        print("  " + (said.split("read →")[-1].strip() if said else "no read reported in 120 s"))
        if "no line waiting" in said:
            break
    waiting = {w["messageId"]: w for w in book(p).get("pending", [])}
    ours = {mid: w for mid, w in waiting.items() if w["chat"] == CHAT}
    for w in ours.values():
        print(f"  waiting  {w['kind']:6} · {w['text'][:50]} · before: {(w.get('before') or '')[:30]} · model {w.get('model')}")
    target = next((w for w in ours.values() if w["kind"] != "ask" and w.get("before")), None) or next((w for w in ours.values() if w["kind"] != "ask"), None)
    other = next((w for w in ours.values() if target is None or w["messageId"] != target["messageId"]), None)
    if target is None:
        p.failures.append(f"no planted line was read as anything but a question: {[w['kind'] for w in ours.values()]}")
        print("FAILED:\n" + "\n".join(p.failures))
        return 1
    # TODAY, one swipe left of HOME; the fold sits under the day.
    front(p)
    # Across the clock, not the NEEDS YOU stack (a swipe there turns its cards, not the page).
    p.shell("input swipe 900 450 100 450 300")
    time.sleep(2.5)
    fold = find(p, r"^Skye read \d+ lines? today")
    if fold is None:
        p.failures.append("TODAY shows no 'Skye read N lines today' fold")
        print("FAILED:\n" + "\n".join(p.failures))
        return 1
    p.tap((fold[0] + fold[2]) // 2, (fold[1] + fold[3]) // 2)
    time.sleep(1.5)
    p.crashed("open the fold")
    # A dismissed answer is no answer: NOT NOW leaves the reading waiting.
    if other is not None:
        box = find(p, re.escape(other["text"][:24]), scrolls=4)
        if box:
            long_press(p, box)
            time.sleep(1.2)
            p.tap_text(r"^NOT NOW$")
            time.sleep(1.2)
            still = any(w["messageId"] == other["messageId"] for w in book(p).get("pending", []))
            print(f"  dismissed  “{other['text'][:40]}” · {'still waiting' if still else 'GONE'}")
            if not still:
                p.failures.append("NOT NOW took a reading off the waiting list")
    box = find(p, re.escape(target["text"][:24]), scrolls=4)
    if box is None:
        p.failures.append(f"the line “{target['text'][:40]}” is not in the fold")
        print("FAILED:\n" + "\n".join(p.failures))
        return 1
    long_press(p, box)
    time.sleep(1.2)
    shown = [l for l, _ in p.ui()]
    print("  held     " + " · ".join(l for l in shown if l in ("Right", "Wrong", "Not useful") or l.startswith("Skye read this as"))[:140])
    if not p.tap_text(r"^Wrong$"):
        p.failures.append(f"holding a line showed no Wrong: {shown[:8]}")
    time.sleep(1)
    if not p.tap_text(r"^A question to me$"):
        p.failures.append(f"Wrong showed no 'A question to me': {[l for l, _ in p.ui()][:12]}")
    time.sleep(2)
    p.crashed("answer a reading")
    label = next((l for l in book(p).get("labels", []) if l["messageId"] == target["messageId"]), None)
    if label is None:
        p.failures.append("labels.json has no label for the line")
    else:
        print("  labels.json → " + json.dumps({k: label.get(k) for k in ("text", "kind", "outcome", "correct", "source", "before", "group", "choices", "taxonomy", "prompt", "model", "teacher")}, ensure_ascii=False))
        want = {"outcome": "wrong", "correct": "ask", "source": "line", "text": target["text"]}
        for k, v in want.items():
            if label.get(k) != v:
                p.failures.append(f"label {k} is {label.get(k)!r}, not {v!r}")
        for k in ("before", "taxonomy", "prompt", "model"):
            if not label.get(k):
                p.failures.append(f"label has no {k}")
    print()
    if p.failures:
        print("FAILED:\n" + "\n".join(p.failures))
        return 1
    print("gate passed")
    return 0


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--serial", required=True)
    ap.add_argument("--no-plant", action="store_true", help="answer the readings already waiting")
    a = ap.parse_args()
    sys.exit(run(a.serial, plant=not a.no_plant))
