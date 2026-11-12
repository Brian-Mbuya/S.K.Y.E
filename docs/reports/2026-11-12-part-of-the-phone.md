# Skye as part of the phone, and her first Jarvis ability (12 Nov 2026) 📱🤖

Written for ChatGPT's review. Branch `integration-2026-11-12`, on top of the green gate
(`2026-11-12-green-gate.md`). Brian's ask: "make something so seamlessly compatible with its OS that it seems like
its extension, and add the necessary abilities that Jarvis has."

## The phone, read over USB (read-only)

TECNO KI7, **Android 13 (API 33), HiOS 12.6**, Helio G88. Skye already holds: the **home** role (she is the
launcher), the notification listener, the accessibility service, usage access, exact alarms, a widget, a quick
settings tile, a share target (a place from Maps), and she is off the battery optimiser's list.

What she did **not** hold: the **assistant** role (HiOS's own assistant has it), a place in the **text-selection
menu**, and Do Not Disturb access.

## What was built (three small things, no new permission)

### 1. Select text anywhere → "Skye" ✂️

`launcher/SkyeLineActivity` answers Android's `PROCESS_TEXT`. Select words in WhatsApp, Chrome, a PDF, anywhere;
the text menu shows **Skye**; her one-line bar opens over the app with the words in it, read as if he had typed
them (the chips say Deadline · COSC 434 · Fri · 14:00 before anything is saved). Enter saves; a tap outside closes
and keeps nothing.

- It is the launcher's own `CaptureBar` and `CaptureViewModel`: a line means here exactly what it means on HOME.
- Selected text is someone else's words. It is only ever **placed in the field**, never run. Line breaks become
  spaces and it is cut at 300 characters.

### 2. The assistant gesture → Skye's bar 🫳

The same activity answers `ACTION_ASSIST`. Once Brian picks Skye under Settings → Default apps → Digital assistant
app, the phone's assistant gesture opens her bar, empty, with the cursor in it. **I did not change that setting**:
it is his to choose (his standing rule on phone settings), and I could not confirm in advance that HiOS routes its
gesture to a third-party assistant. That is a device test below.

`CaptureBar` gained one optional parameter (`focus`), so the field takes the cursor when opened from outside.

### 3. The consequence pass: `brain/Collisions` 🧠

The first Jarvis ability: **joining facts.** His next 72 hours are compared two at a time, in plain code:

| Kind | Rule | Weight |
|---|---|---|
| OVERLAP | Two fixed things share ≥ 15 minutes | 3 with a class, else 2 |
| TIGHT | One ends and the next starts < 15 minutes later, in a different named place (or a located event next to one with no place) | 2 |
| PREP | A deadline whose eve already has ≥ 6 h fixed; says which earlier days are open | 3 |

- "Fixed" is a class or an event with hours. Meals, gym, revision, reminders and all-day events can move, so they
  never collide.
- One session heard in two groups is not a clash with itself (same start, shared title words).
- Online venues are never "too far".
- **At most one is said**: the heaviest, then the soonest. It is one NEEDS YOU card (`SKYE · AHEAD`) with one
  button, **Noted**. No push, no sound. It changes no alarm, no plan, no class state. "Noted" holds until the day
  itself changes (the id includes what is booked).
- No model anywhere in it.

The case that asked for it was live on his phone this morning: a full Saturday in Nairobi until 18:00, a night
out in Chuka from 18:00, a CAT on Sunday. The test `his Saturday` builds exactly that and expects:
"COSC 434 CAT: the day before is full — Sat 14 Nov has 12 h booked (…). Today and Friday are the days to prepare."

Also added: an `AHEAD` section in her state dump (`brain/Dump`), so the result can be read off the phone over USB.

## Files

| File | Change |
|---|---|
| `brain/Collisions.kt` | New: the rules, and `CollisionsNoted` (ids he answered) |
| `launcher/SkyeLineActivity.kt` | New: the bar over any app |
| `AndroidManifest.xml` | The activity, with `PROCESS_TEXT` and `ASSIST` filters |
| `capture/CaptureBar.kt` | Optional `focus` |
| `ui/HomeViewModel.kt` | `HomeUiState.collision` |
| `launcher/HomePage.kt` | `collisionEntry` in NEEDS YOU |
| `brain/Dump.kt` | `AHEAD` section |
| `brain/CollisionsTest.kt`, `launcher/SkyeLineTest.kt` | 12 + 3 tests |

## Tests

- `CollisionsTest` (12) and `SkyeLineTest` (3): green on the Dell with the JVM in UTC.
- Full suite, assemble, and device-test compile: see "Results" below.

## Known limits (honest list)

- TIGHT knows names, not distance. "Nairobi" and "Chuka" are different strings, not 170 km. Two unlabelled classes
  back to back say nothing.
- The night out is on the phone as a 2-hour block (18:00–20:00), because that is how the chat line was read. So the
  "short night before the CAT" rule was **not** built: it would not have fired on the real data. PREP catches the
  day instead.
- Money due before money arrives is not built (there is no income model).
- A wrongly read chat event can produce a wrong card. It is a card he can dismiss, which is why it has no push.
- The card can be dismissed only with "Noted"; there is no "this isn't a clash" answer yet to teach her.

## Not in this change

Battery work, voice removal, the push budget, the clock fix. Those are milestones 1 and 2 of the blueprint and are
still next. This change was pulled forward because Brian asked for it by name.

## Results

| Check | Result |
|---|---|
| Local, JVM in UTC: assemble, full unit suite, device-test compile | ✅ BUILD SUCCESSFUL |
| CI run 43191529953 at 9138d6a | ✅ server and android green |
| Release built from 9138d6a, signed with the existing key | ✅ **0.2.local.626** (code 1506814) |
| Installed over 609 on the TECNO (push, then `pm install -r`) | ✅ Success, 12 Nov 12:43 EAT, data kept |
| Still the launcher; notification listener and accessibility still on | ✅ read from the phone |
| Reminders armed before and after the update | ✅ identical list |
| "Skye" registered for selected text and for the assist action | ✅ in the package manager |
| The collision check on his real data | ✅ see below |

Read from her own dump on the phone, one minute after the update:

```
== AHEAD (two things that cannot both happen, next 72 h)
  PREP w3 «COSC 434 — CAT/test Sunday: the day before is full» Sat 14 Nov has 12 h booked (DevFest Nairobi 2026
    08:00–18:00, … Mitini Lounge 18:00–20:00). Today and Friday are the days to prepare.
  TIGHT w2 «No time between DevFest Nairobi 2026 and … Mitini Lounge» … ends 18:00 at The Sarit Expo Centre …
```

**Not verified, and why:** he was using the phone (WhatsApp in front), so I did not open anything over him. Nobody
has yet *seen* the card on HOME, used "Skye" in a text menu, or tried the assistant gesture. Those three are his to
try; each is one tap.

**Found while checking:** the phone now holds this CAT three times: two deadlines on **Fri 23:59** and one on
**Sunday**, plus two reminder sets. The card speaks about Sunday. If the CAT moved to Friday, the Sunday copy is
stale and the card is wrong for that reason. One deadline, one reminder set is milestone 2.

**Also in this build, never device-tested before:** the gym and class fixes from `fixes-2026-11-12` and the five
calendar commits after 609. They are unit-tested only. The gym and class tests (D1, D2 in the review plan) still
need a real gym visit and a real class.

**Rollback:** Android will not install 609 over 626. Going back means rebuilding e2bc5bd with a newer version code;
data is kept either way.
