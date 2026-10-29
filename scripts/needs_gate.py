"""NEEDS YOU on a real phone (2026-10-22, Brian: "answer still does nothing" and "not every message should be plastered
there"). Drives the test copy (com.jarvis.app.debug), never the release:

    python scripts/needs_gate.py --serial 097835432F105557

It clears the test copy's questions and inbox, plants three synthetic direct-chat lines, opens HOME and checks:
  - small talk ("Uko poa bro?") from a new person is not in NEEDS YOU; an ask Skye could plan ("meeting at 4pm
    tomorrow") is;
  - Skye's question: "Answer" opens its options, picking one and answering takes the question away, and the answer is
    kept in the test copy's skye_questions.
Exit code 1 when any of that is not so.
"""

from __future__ import annotations

import argparse
import re
import sys
import time

import smoke
from smoke import Phone

PKG = "com.jarvis.app.debug"
smoke.PKG = PKG

SMALL_TALK = ("Kamau", ["Uko poa bro?", "How was your day?"])
PLANNABLE = ("Wanjiru", ["Are we meeting at 4pm tomorrow?"])


def sim(p: Phone, *args: str) -> None:
    p.shell("am broadcast -a com.jarvis.app.debug.SIM -p " + PKG + " " + " ".join(args))


def front(p: Phone) -> None:
    p.shell(f"am start -n {PKG}/com.jarvis.app.launcher.LauncherActivity")
    time.sleep(3)
    for _ in range(2):
        if p.tap_text(r"^GOT IT$|^Later$"):
            time.sleep(1.2)


def labels(p: Phone) -> list[str]:
    return [label for label, _ in p.ui()]


def run(serial: str) -> int:
    p = Phone(serial)
    p.clear_log()
    p.shell(f"am force-stop {PKG}")
    p.shell(f"run-as {PKG} rm -f shared_prefs/skye_questions.xml shared_prefs/skye_inbox.xml")
    front(p)
    for sender, lines in (SMALL_TALK, PLANNABLE):
        for text in lines:
            sim(p, "--es op message", f"--es title '{sender}'", f"--es sender '{sender}'", "--ez group false", f"--es text '{text}'")
            time.sleep(1.5)
    p.shell(f"am force-stop {PKG}")
    front(p)
    time.sleep(2)
    home = labels(p)
    print("  HOME     " + " · ".join(home)[:400])

    # Every item NEEDS YOU holds: a tap on its header lists them all.
    if not p.tap_text(r"^NEEDS YOU$"):
        p.failures.append("HOME shows no NEEDS YOU")
    time.sleep(1.5)
    listed = labels(p)
    print("  ALL      " + " · ".join(listed)[:400])
    if any(l.startswith(SMALL_TALK[0]) for l in listed + home):
        p.failures.append(f"{SMALL_TALK[0]}'s small talk is in NEEDS YOU")
    if not any(l.startswith(PLANNABLE[0]) for l in listed + home):
        p.failures.append(f"{PLANNABLE[0]}'s plannable ask is not in NEEDS YOU")
    question = next((l for l in listed + home if l.endswith("?") and re.match(r"^(When|Which|How|What|Where|Is|Do)\b", l)), None)
    p.key("KEYCODE_BACK")
    time.sleep(1)
    front(p)

    # Skye's question: its Answer, on the card or its row, opens the options.
    if question is None:
        p.failures.append("no question from Skye in NEEDS YOU")
    else:
        print(f"  question “{question}”")
        if not p.tap_text(r"^Answer$"):
            # Not the top card: open it from the list.
            p.tap_text(r"^NEEDS YOU$")
            time.sleep(1.5)
            p.tap_text(re.escape(question[:30]))
        time.sleep(1.5)
        sheet = labels(p)
        print("  SHEET    " + " · ".join(sheet)[:300])
        chips = [l for l in sheet if l in ("Afternoons", "Evenings", "Late nights", "Weekends", "I don't", "Doesn't apply") or re.match(r"^COSC|^\d+ (min|Dec)|^Pick up to", l)]
        if not chips:
            p.failures.append(f"Answer opened no options: {sheet[:10]}")
        else:
            pick = next((c for c in chips if not c.startswith("Pick up to") and c != "Doesn't apply"), chips[0])
            p.tap_text("^" + re.escape(pick) + "$")
            time.sleep(1)
            # A multi-pick sends with its Answer button; a single pick has already answered.
            p.tap_text(r"^Answer · \d+$")
            time.sleep(2)
            p.crashed("answer the question")
            kept = p.adb("exec-out", "run-as", PKG, "cat", "shared_prefs/skye_questions.xml")
            print(f"  picked   {pick} → skye_questions: {'kept' if pick.replace(chr(39), '&apos;') in kept or pick in kept else 'NOT KEPT'}")
            if pick not in kept and pick.replace("'", "&apos;") not in kept:
                p.failures.append(f"the answer {pick!r} was not kept")
            front(p)
            if question in labels(p):
                p.failures.append("the question is still on HOME after it was answered")
    p.crashed("needs you")

    # The brief (2026-10-22): it opens by itself as a sheet, once; "Got it" takes it off HOME.
    sim(p, "--es op brief_show", "--ez on true")
    time.sleep(1)
    p.shell(f"am force-stop {PKG}")
    front(p)
    time.sleep(2)
    popped = labels(p)
    print("  BRIEF    " + " · ".join(popped)[:300])
    if not any(l.startswith("SKYE · BRIEF") for l in popped) or "Good morning" not in popped:
        p.failures.append("the brief did not open by itself")
    elif not p.tap_text(r"^Got it$"):
        p.failures.append("the brief's sheet has no Got it")
    else:
        time.sleep(2)
        if "Good morning" in labels(p):
            p.failures.append("the brief is still on HOME after Got it")
        p.shell(f"am force-stop {PKG}")
        front(p)
        time.sleep(2)
        if "Good morning" in labels(p):
            p.failures.append("the brief came back after Got it")
    sim(p, "--es op brief_show", "--ez on false")
    p.crashed("brief")
    print()
    if p.failures:
        print("FAILED:\n" + "\n".join(p.failures))
        return 1
    print("gate passed")
    return 0


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--serial", required=True)
    sys.exit(run(ap.parse_args().serial))
