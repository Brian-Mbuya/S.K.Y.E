# 2026-12-02 — Three lines Skye missed on Wed 2 Dec

From Brian's screenshots and the phone's own dump (build 775).

| Line | What Skye did | Why | Fix |
| --- | --- | --- | --- |
| Mr Saif in "Saif's group 4th year project": "let's say around 11.30", "My office SRP. L502" | Read as FYI | `ChatPlans` read plans only in one-to-one chats | `ChatPlans.workingGroup`: project/supervisor groups, or any group where a lecturer (Mr/Dr/Prof/Madam) writes, are read for plans too |
| EB1/CS/23 07:35: "No COSC428, continue doing the project and prepare for a sit-in cat (… dates not confirmed)" | An undated "COSC 428 — CAT" (right) and the 10:00 class left on (wrong) | `CANCEL` wanted "no COSC 428 class"; and an assessment line never went to the class reader | `CANCEL` reads "no <unit>," / "no <unit> today"; `MessageIntake` runs the class reader on an assessment line for a cancellation |
| Forwarded ECCU exhibition poster (exhibition 4 Dec) | Read as FYI | The dates are inside the image; the notification carries only the caption | Not fixed: needs reading images |

Tests: `MissedLines1202Test` (the cancel line, "no cosc 428 notes" is not a cancel, working groups, "11.30").
Build 776 installed on his phone; today's items were left for him to tell Skye (the phone dropped off USB).
