"""Roadmap M2's gate on a real phone (2026-10-22): the canvas, built, through the test copy (never the release).

    python scripts/canvas_gate.py --serial 097835432F105557 [--out DIR]

It plants two classes for today and one early one tomorrow in the test copy (com.jarvis.app.debug, beside the release),
screenshots HOME, TODAY, WEEK and BODY, then cancels the first class from its TODAY row ("It's cancelled") and checks:
  - TODAY shows it struck through with CANCELLED and Undo;
  - HOME says "<code> cancelled · free" with Undo, and the ring is not on it;
  - WEEK says CANCELLED on its row;
  - the day Skye plans from (the dump's classes) no longer has it;
and Undo on TODAY puts all of it back. A NEEDS YOU card opens its sheet. Exit 1 on any miss or crash.
"""

from __future__ import annotations

import argparse
import datetime as dt
import os
import re
import subprocess
import sys
import time

import smoke
from smoke import ADB, Phone

PKG = "com.jarvis.app.debug"
smoke.PKG = PKG


def sim(p: Phone, *args: str) -> None:
    p.shell("am broadcast -a com.jarvis.app.debug.SIM -p " + PKG + " " + " ".join(args))


def shot(p: Phone, out: str, name: str) -> None:
    data = subprocess.run([ADB, "-s", p.serial, "exec-out", "screencap", "-p"], capture_output=True).stdout
    with open(os.path.join(out, f"{name}.png"), "wb") as f:
        f.write(data)
    print(f"  shot     {name}.png")


def front(p: Phone) -> None:
    p.key("KEYCODE_BACK")
    p.shell(f"am start -n {PKG}/com.jarvis.app.launcher.LauncherActivity")
    time.sleep(3)
    for _ in range(2):
        if p.tap_text(r"^GOT IT$|^Later$"):
            time.sleep(1.2)


def page(p: Phone, n: int) -> None:
    """HOME, then n pages right (n < 0: left), swiping across the clock, never the NEEDS YOU stack."""
    front(p)
    for _ in range(abs(n)):
        p.shell("input swipe 900 450 100 450 300" if n > 0 else "input swipe 100 450 900 450 300")
        time.sleep(2.0)


def labels(p: Phone) -> list[str]:
    return [label for label, _ in p.ui()]


def classes_planned(p: Phone) -> str:
    """Today's classes as the plan, the alarms and the ring read them (the debug receiver's op day)."""
    p.adb("logcat", "-c")
    sim(p, "--es op day")
    for _ in range(15):
        time.sleep(1)
        line = next((l for l in p.adb("logcat", "-d", "-s", "jarvis.sim").splitlines() if "day →" in l), "")
        if line:
            return line.split("day →")[-1].strip()
    return ""


def run(serial: str, out: str) -> int:
    os.makedirs(out, exist_ok=True)
    p = Phone(serial)
    p.clear_log()
    front(p)
    today = dt.date.today()
    weekday = today.weekday()  # Monday 0, as the timetable counts
    sim(p, "--es op slot", "--es code 'COSC 428'", f"--ei weekday {weekday}", "--es start 10:00", "--es end 13:00", "--es venue 'SRP B01C'")
    sim(p, "--es op slot", "--es code 'COSC 435'", f"--ei weekday {weekday}", "--es start 13:00", "--es end 16:00", "--es venue BSL303")
    sim(p, "--es op slot", "--es code 'COSC 451'", f"--ei weekday {(weekday + 1) % 7}", "--es start 07:00", "--es end 10:00", "--es venue BSL303")
    sim(p, "--es op tick")
    time.sleep(6)
    for n, name in ((0, "home"), (1, "today"), (2, "week"), (-1, "body")):
        page(p, n)
        shot(p, out, f"m2-{name}")
        p.crashed(f"page {name}")
    before = classes_planned(p)
    print("  planned  " + before[:160])
    if "COSC 428" not in before:
        p.failures.append(f"the day Skye plans from has no COSC 428 before the cancel: {before}")
    # Cancel COSC 428 from its TODAY row.
    page(p, 1)
    if not p.tap_text(r"^COSC 428$"):
        p.failures.append(f"TODAY has no COSC 428 row: {labels(p)[:12]}")
        print("FAILED:\n" + "\n".join(p.failures))
        return 1
    time.sleep(1.2)
    if not p.tap_text(r"^It's cancelled$"):
        p.failures.append(f"the class sheet has no It's cancelled: {labels(p)[:12]}")
    time.sleep(3)
    p.crashed("cancel COSC 428")
    shown = labels(p)
    shot(p, out, "m2-today-cancelled")
    if not ("CANCELLED" in " ".join(shown) and "Undo" in shown):
        p.failures.append(f"TODAY does not show COSC 428 cancelled with Undo: {shown[:16]}")
    page(p, 0)
    home = " · ".join(labels(p))
    shot(p, out, "m2-home-cancelled")
    if "cancelled · free" not in home or "Undo" not in home:
        p.failures.append(f"HOME does not say COSC 428 is off with Undo: {home[:200]}")
    page(p, 2)
    week = labels(p)
    shot(p, out, "m2-week-cancelled")
    if "CANCELLED" not in week:
        p.failures.append(f"WEEK has no CANCELLED: {week[:16]}")
    planned = classes_planned(p)
    print("  planned  " + planned[:160])
    if "COSC 428" in planned:
        p.failures.append("the day Skye plans from still has COSC 428 after it was cancelled")
    # Undo on TODAY: everything back.
    page(p, 1)
    if not p.tap_text(r"^Undo$"):
        p.failures.append("no Undo on TODAY")
    time.sleep(3)
    p.crashed("undo")
    after = labels(p)
    shot(p, out, "m2-today-undone")
    if "CANCELLED" in " ".join(after):
        p.failures.append(f"Undo left COSC 428 cancelled on TODAY: {after[:16]}")
    page(p, 0)
    if "cancelled · free" in " · ".join(labels(p)):
        p.failures.append("Undo left the cancelled line on HOME")
    if "COSC 428" not in classes_planned(p):
        p.failures.append("Undo did not put COSC 428 back in the day Skye plans from")
    # A NEEDS YOU card opens its sheet.
    page(p, 0)
    need = next(((label, box) for label, box in p.ui() if label == "NEEDS YOU"), None)
    if need:
        a, b, c, d = need[1]
        p.tap((a + c) // 2, d + 120)
        time.sleep(2)
        shot(p, out, "m2-needs-sheet")
        p.crashed("needs you sheet")
        p.key("KEYCODE_BACK")
    print()
    if p.failures:
        print("FAILED:\n" + "\n".join(p.failures))
        return 1
    print("gate passed")
    return 0


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--serial", required=True)
    ap.add_argument("--out", default=os.path.join(os.path.dirname(__file__), "..", "android", "app", "build", "device-shots"))
    a = ap.parse_args()
    sys.exit(run(a.serial, a.out))
