"""Drive the installed Jarvis over adb, as he would, and fail on any crash (2026-10-12).

Brian: "the last one you installed … the app crashes the moment anything is typed … you never actually
do". JVM tests use Java's regex; the phone uses Android's (ICU), which rejected a pattern the tests
accepted. Nothing counts as done until this has run on a real device or the emulator:

    python scripts/smoke.py --serial 097835432F105557            # his phone
    python scripts/smoke.py --serial emulator-5554               # the emulator

It opens the launcher, types every line in LINES into the bar (the tell line must appear, the app must
live), presses Enter on the safe ones, opens the drawer, the JARVIS page and Settings, and reads logcat
for FATAL EXCEPTION / ANR after each step. Exit code 1 on any crash. Nothing is sent to anyone: lines
that would act (reminders, replies) are typed and cleared, never entered, unless --enter-all.
"""

from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

ADB = os.environ.get("ADB", r"B:\JarvisAI\android\sdk\platform-tools\adb.exe")
PKG = "com.jarvis.app"

# Typed and cleared: every kind of line the bar reads. Safe ones (no side effect) are also entered.
LINES = [
    ("hello", True),
    ("what's next", True),
    ("browse the internet for information about chuka university", True),
    ("look up Kenya", True),
    ("I'm at the library", False),
    ("I'm at hillside", False),
    ("we are going to church", True),
    ("remind me to call mum kesho saa nane", False),
    ("remind me to take vitamins every day at 8am", False),
    ("wake me at 6:30 every weekday", False),
    ("move my alarm to 6:30", False),
    ("no alarm tomorrow", False),
    ("my alarms", True),
    ("CAT ya 434 ni Jumatano saa tatu asubuhi", False),
    ("COSC 451 assignment due Friday 5pm", False),
    ("delete all my tasks", False),
    ("reply to Kevin: see you at 4pm", False),
    ("tell me that story", False),
    ("timer 20", False),
    ("open whatsapp", False),
    ("status", True),
    ("why is revision at 15:00?", True),
    ("Tukutane saa ngapi kesho?", True),
    ("saa 8 asubuhi", False),
    # 2026-10-12: the news, and lines that were misread before.
    ("what's the news", True),
    ("is the lecturers strike still on?", True),
    ("remind me in 30 minutes to check the food", False),
    ("am I free tomorrow at 2", True),
    # 2026-10-13: a checklist, and "not today".
    ("pack for the trip: charger, ID and shirts", False),
    ("not today walk", False),
    ("heading to campus", False),
    ("I'm home", False),
    ("done with the 451 assignment", False),
    ("don't remind me about vitamins anymore", False),
    ("skip 428 today", False),
    ("buy bread when I'm in town", False),
    ("COSC 434 CAT next week Wednesday", False),
    ("nikumbushe kununua maziwa jioni", False),
    ("gym at 6 every morning", False),
    ("50% off pizza [promo] (today) {now} \\ / | ? * +", False),
    ("/", False),
]


class Phone:
    def __init__(self, serial: str) -> None:
        self.serial = serial
        self.failures: list[str] = []

    def adb(self, *args: str, check: bool = False, timeout: int = 60) -> str:
        r = subprocess.run([ADB, "-s", self.serial, *args], capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=timeout)
        if check and r.returncode != 0:
            raise RuntimeError(r.stderr)
        return r.stdout

    def shell(self, cmd: str) -> str:
        return self.adb("shell", cmd)

    def clear_log(self) -> None:
        self.adb("logcat", "-c")
        self.adb("logcat", "-b", "crash", "-c")

    def crashed(self, step: str) -> bool:
        crash = self.adb("logcat", "-d", "-b", "crash")
        main = self.adb("logcat", "-d", "-s", "AndroidRuntime:E", "ActivityManager:E")
        bad = [l for l in (crash + main).splitlines() if PKG in l and ("FATAL" in l or "ANR in" in l or "Process: " in l)]
        # Only Skye's own crashes (2026-10-14): uiautomator's dump dies now and then on a node that went away mid-read
        # ("AccessibilityNodeInfo.getContentDescription() on a null object"), and that is the robot's eye, not the app.
        ours = any(f"Process: {PKG}" in block[:300] for block in crash.split("FATAL EXCEPTION")[1:])
        if bad or ours:
            cause = [l for l in crash.splitlines() if "Caused by" in l or "Exception" in l][:4] or bad[:3]
            # An ANR leaves no exception: keep what the main log said, and the trace's subject, before the log is cleared.
            if any("ANR in" in l for l in bad):
                cause += [l for l in main.splitlines() if "Reason:" in l][:2]
            self.failures.append(f"{step}: CRASH " + " | ".join(c.split("AndroidRuntime:")[-1].strip() for c in cause))
            return True
        return False

    def ui(self) -> list[tuple[str, tuple[int, int, int, int]]]:
        self.shell("uiautomator dump /sdcard/jarvis_ui.xml")
        xml = self.shell("cat /sdcard/jarvis_ui.xml")
        out = []
        try:
            root = ET.fromstring(xml[xml.find("<"):])
        except ET.ParseError:
            return out
        for n in root.iter("node"):
            label = n.get("text") or n.get("content-desc") or ""
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
            if label and m:
                out.append((label, tuple(int(x) for x in m.groups())))  # type: ignore[misc]
        return out

    def fields(self) -> list[tuple[int, int, int, int]]:
        """The text fields on screen, top first."""
        self.shell("uiautomator dump /sdcard/jarvis_ui.xml")
        xml = self.shell("cat /sdcard/jarvis_ui.xml")
        try:
            root = ET.fromstring(xml[xml.find("<"):])
        except ET.ParseError:
            return []
        out = []
        for n in root.iter("node"):
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
            if m and "EditText" in (n.get("class") or ""):
                out.append(tuple(int(x) for x in m.groups()))  # type: ignore[misc]
        return sorted(out, key=lambda b: b[1])

    def tap(self, x: int, y: int) -> None:
        self.shell(f"input tap {x} {y}")

    def tap_text(self, pattern: str) -> bool:
        for label, (a, b, c, d) in self.ui():
            if re.search(pattern, label, re.I):
                self.tap((a + c) // 2, (b + d) // 2)
                return True
        return False

    def type(self, text: str, chunk: int = 8, pause: float = 0.25) -> None:
        # adb's input text: spaces as %s, shell metacharacters escaped.
        # No outer quotes: each character the device's shell would read is escaped on its own.
        # In pieces, as fingers would: adb's one long burst of key events outran a slow emulator.
        for i in range(0, len(text), chunk):
            piece = text[i : i + chunk]
            safe = re.sub(r"([\\'\"`$&|;<>()\[\]{}*?!#~^])", r"\\\1", piece).replace(" ", "%s")
            self.adb("shell", f"input text {safe}")
            time.sleep(pause)

    def key(self, k: str) -> None:
        self.shell(f"input keyevent {k}")

    def foreground(self) -> str:
        return self.shell("dumpsys window | grep -m1 mCurrentFocus")


def home(p: Phone) -> None:
    p.key("KEYCODE_BACK")
    p.shell(f"am start -n {PKG}/.launcher.LauncherActivity")
    time.sleep(2.5)


def taps(p: Phone, change: bool) -> None:
    """Skye is more than the bar (2026-10-14, Brian: "the input bar isn't the only feature Skye has … why can't i just
    tap on the task and modify or edit however i want"): what a thumb does, each step checked for a crash. With
    [change] (the emulator), a task is renamed and moved to tomorrow on its sheet and the change must show."""
    home(p)
    # Every page by swiping (redesign v2: no page names, no INBOX): BODY left of HOME, TODAY and WEEK right. On each, a
    # swipe up must open the drawer (its search field shows), and a back closes it.
    def page_check(name: str, expect: str) -> None:
        time.sleep(2.0)
        shown = [l for l, _ in p.ui()]
        ok = any(re.search(expect, l) for l in shown)
        p.shell("input swipe 540 1700 540 500 250")
        time.sleep(1.5)
        drawer = any(re.search(r"Search apps|search apps|MATCHES|Commands", l) for l in [l for l, _ in p.ui()])
        p.key("KEYCODE_BACK")
        time.sleep(1.0)
        print(f"  page     {name:8} {'ok' if ok else 'MISSING ' + expect} · drawer {'opens' if drawer else 'DID NOT OPEN'} · " + " · ".join(shown[:5])[:120])
        if not ok:
            p.failures.append(f"page {name} shows none of {expect}: {shown[:8]}")
        if not drawer:
            p.failures.append(f"swipe up on {name} did not open the drawer")
        p.crashed(f"page {name}")

    page_check("HOME", r"NEEDS YOU|FOR NOW|NOW|NEXT UP|NOTHING ON")
    p.shell("input swipe 100 1200 900 1200 300")
    page_check("BODY", r"LAST NIGHT|PULSE|BODY")
    home(p)
    p.shell("input swipe 900 1200 100 1200 300")
    page_check("TODAY", r"TODAY")
    p.shell("input swipe 900 1200 100 1200 300")
    page_check("WEEK", r"CLASSES|MONEY|WEEK")
    home(p)
    # Skye's question card: "Later" puts it off a day.
    if any(l == "SKYE ASKS" for l, _ in p.ui()):
        p.tap_text(r"^LATER$")
        time.sleep(1.5)
        print("  tapped   Skye's question · later")
        p.crashed("question card")
    # EDIT › under Next up opens its sheet; Close leaves it as it was.
    if p.tap_text(r"^EDIT ›$"):
        time.sleep(1.5)
        sheet = [l for l, _ in p.ui()]
        ok = any(l in ("TASK", "REMINDER", "IN YOUR PLAN") for l in sheet)
        print(f"  tapped   EDIT under Next up · sheet {'open' if ok else 'MISSING'}")
        if not ok:
            p.failures.append(f"EDIT › opened no sheet: {sheet[:6]}")
        p.tap_text(r"^Close$")
        time.sleep(1)
        p.crashed("EDIT under Next up")
    # The JARVIS page's list: tap the checklist task the bar made, rename it, move it to tomorrow, save.
    home(p)
    p.shell("input swipe 900 1200 100 1200 300")
    time.sleep(2.5)
    found = False
    for _ in range(6):
        if p.tap_text(r"^pack for the trip"):
            found = True
            break
        p.shell("input swipe 540 1700 540 900 400")
        time.sleep(1.2)
    if not found:
        print("  (no task to tap on the JARVIS page)")
        return
    time.sleep(1.5)
    sheet = [l for l, _ in p.ui()]
    if "TASK" not in sheet or "Save" not in sheet:
        p.failures.append(f"tapping a task opened no task sheet: {sheet[:8]}")
        return
    print("  tapped   a task · its sheet: " + " · ".join(l for l in sheet if l in ("Today", "Tomorrow", "No date", "Date…", "Save", "Done ✓", "Delete"))[:120])
    if change:
        fields = p.fields()
        if fields:
            a, b, c, d = fields[0]
            p.tap((a + c) // 2, (b + d) // 2)
        time.sleep(0.8)
        p.key("KEYCODE_MOVE_END")
        p.type(" v2", chunk=3, pause=0.5)
        p.tap_text(r"^Tomorrow$")
        time.sleep(0.5)
        p.tap_text(r"^Save$")
        time.sleep(2.5)
        shown = [l for l, _ in p.ui()]
        saved = any("pack for the trip v2" in l for l in shown)
        print(f"  edited   a task on its sheet · renamed {'and shown' if saved else 'NOT SHOWN'}")
        if not saved:
            p.failures.append(f"the task sheet's Save did not show the new name: {[l for l in shown if 'pack' in l.lower()][:3]}")
    else:
        p.tap_text(r"^Close$")
    p.crashed("edit a task on its sheet")


def run(serial: str, enter_all: bool, only: str | None = None) -> int:
    p = Phone(serial)
    p.clear_log()
    p.shell("input keyevent KEYCODE_WAKEUP")
    p.shell(f"am start -n {PKG}/.launcher.LauncherActivity")
    time.sleep(5)
    # A cold start on the (translated, software-drawn) emulator can miss the 5 s focus window: warm up first.
    if serial.startswith("emulator"):
        time.sleep(25)
        p.clear_log()
        p.shell(f"am start -n {PKG}/.launcher.LauncherActivity")
        time.sleep(5)
    if p.crashed("open the launcher"):
        print("\n".join(p.failures))
        return 1
    print("launcher:", p.foreground().strip())
    def open_bar() -> bool:
        # Home, fresh each line: an answer card or a stray tap can leave the drawer anywhere.
        p.key("KEYCODE_BACK")
        p.key("KEYCODE_BACK")
        p.shell(f"am start -n {PKG}/.launcher.LauncherActivity")
        time.sleep(2.5)
        # A first-run sheet ("GOT IT") stands over the home screen on a fresh install.
        if p.tap_text(r"^GOT IT$"):
            time.sleep(1.5)
        ok = p.tap_text(r"Search apps, or tell Skye")
        time.sleep(1.5)
        return ok

    ok = open_bar()
    # The emulator draws in software: a cold one can stall its render thread past an ANR (10-12: "No response to
    # onStopJob", main waiting on hwui). Say Wait once and go on; logged, so a real hang still shows.
    if not ok and serial.startswith("emulator") and "Not Responding" in p.foreground():
        print("  (emulator ANR dialog — tapping Wait once)")
        p.tap_text(r"^Wait$")
        time.sleep(10)
        ok = open_bar()
    if not ok:
        p.failures.append("could not find the bar on the home screen: " + p.foreground().strip())
        print("\n".join(p.failures))
        return 1
    baseline = {l for l, _ in p.ui()}
    for line, safe in [(l, s) for l, s in LINES if not only or only.lower() in l.lower()]:
        if not open_bar():
            p.failures.append(f"could not reopen the bar before “{line}”")
            continue
        p.type(line)
        time.sleep(1.5)
        shown = [l for l, _ in p.ui() if l not in baseline]
        # What the field holds (adb's typing must match his) and the tell row under it.
        typed = next((l for l in shown if l.strip().lower() == line.strip().lower()), None)
        tell = " · ".join(l for l in shown if l != typed)[:140]
        if typed is None:
            # adb's key events can drop on a busy emulator: clear and type once more, slower, before calling it a fault.
            p.key("KEYCODE_MOVE_END")
            p.shell("input keyevent " + " ".join(["KEYCODE_DEL"] * 80))
            p.type(line, chunk=4, pause=0.6)
            time.sleep(1.5)
            shown = [l for l, _ in p.ui() if l not in baseline]
            typed = next((l for l in shown if l.strip().lower() == line.strip().lower()), None)
            tell = " · ".join(l for l in shown if l != typed)[:140]
        if typed is None:
            p.failures.append(f"typed “{line}” but the field shows {shown[:3]}")
        status = "crash" if p.crashed(f"type “{line}”") else "ok"
        if status == "ok" and (safe or enter_all):
            p.key("KEYCODE_ENTER")
            time.sleep(1.0 if not safe else 3)
            status = "crash" if p.crashed(f"enter “{line}”") else "entered"
            after = [l for l, _ in p.ui() if l not in baseline and l != typed]
            answer = " · ".join(after)[:240]
            print(f"  {status:8} {line[:44]:44} | {tell}\n           → {answer}")
        else:
            print(f"  {status:8} {line[:44]:44} | {tell}")
        # Clear the field for the next line.
        p.key("KEYCODE_MOVE_END")
        p.shell("input keyevent " + " ".join(["KEYCODE_DEL"] * 80))
        if status == "crash":
            p.clear_log()
    # The rest of the app: back home, the JARVIS page, Settings.
    p.key("KEYCODE_BACK")
    p.key("KEYCODE_BACK")
    taps(p, enter_all)
    p.shell("input swipe 900 1200 100 1200 300")
    time.sleep(2)
    p.crashed("swipe to the JARVIS page")
    p.shell("input swipe 100 1200 900 1200 300")
    time.sleep(1)
    p.shell(f"am start -n {PKG}/.MainActivity")
    time.sleep(4)
    p.crashed("open the app")
    if p.tap_text(r"^Settings$|settings"):
        time.sleep(2)
        for section in ("TIMETABLE", "HOW I LIVE", "MONEY", "ALARMS", "PLACES", "SIGNALS", "QUIET HOURS", "LEARNED", "WATCH", "APP"):
            if p.tap_text(rf"^{section}$"):
                time.sleep(1)
                p.crashed(f"settings {section}")
                p.tap_text(rf"^{section}$")
    p.key("KEYCODE_BACK")
    p.key("KEYCODE_HOME")
    print()
    if p.failures:
        print("FAILED:\n" + "\n".join(p.failures))
        return 1
    print("no crash")
    return 0


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--serial", required=True)
    ap.add_argument("--enter-all", action="store_true")
    ap.add_argument("--only", help="run only the lines containing this text")
    a = ap.parse_args()
    sys.exit(run(a.serial, a.enter_all, a.only))
