# Skye — 2026-10-27 night: plans made in chats, where a task came from, phone steps

Written for ChatGPT's review. Follows `2026-10-27-phone-run.md`.

## Why
Brian: the automatic tasks are good; show where each came from when he taps it; phone steps stopped counting; and a plan
he made with Peggy (Swahili and English, "Uko home saa ngapi?" … "I'll pass by at around 9am for breakfast" … "Who wakes up
at nine") was never a task. Causes found: (1) the line reader reads one line at a time; (2) his own sent messages never
reached the phone — the notification listener dropped lines with no sender, and WhatsApp shows only what others send;
(3) the reinstall dropped the Physical activity permission and nothing said so.

## What changed
| Area | Change | Where |
|---|---|---|
| Plan reader (Dell) | `POST /messages/plan` reads a one-to-one chat's last 12 lines with the P4 into a closed `PlanOut`, then Python vouches: the clock must be said in the lines (digits, "nine", Swahili "saa X"), the day is a day word or the next time that clock comes round, title words must be in the lines else "See <name>". | `server/app/messages/plans.py`, `messages/api.py` |
| Strict schema | Through Instructor the 4B wrote its reasoning into the first string field. New `BrainProvider.reason_schema` passes the JSON schema to Ollama's `format` with every field required (Ollama only holds the shape then), and validates with Pydantic. | `server/app/brain/provider.py` |
| Plan reader (phone) | `ChatPlans`: after each one-to-one line, the thread is read by the Dell, else by Gemma on the phone with the same question; the same checks in Kotlin; one task per plan, due at the plan's time, with its source. Catch-up once per build over the last 18 h. | `ai/ChatPlans.kt`, `brain/MessageIntake.kt` |
| His own lines | Notification replies with no person are kept as his ("You") for the plan reader only (never a task by themselves). With his yes, the Accessibility "hands" service keeps the text he sends in WhatsApp (message box text when send is tapped, chat name from the header), on the phone only. | `sensors/JarvisNotificationListener.kt`, `control/HandsService.kt`, `res/xml/hands_service.xml` |
| Task source | Tasks made while reading a message carry it (a coroutine context element); the task sheet shows "FROM A MESSAGE": chat, who, when, words. | `notifications/ProvenanceBook.kt`, `data/sync/Outbox.kt`, `ui/EditSheet.kt` |
| Steps | Physical activity re-granted on the phone; the watchdog and SYSTEMS list now flag it when missing; the step counter starts on the next worker tick after a grant. | `brain/Watchdog.kt`, `sensors/SelfHealing.kt`, `ui/HomeScreen.kt` |
| Typing | The launcher composes the drawer in its own scope; the grid refilters after a 120 ms pause. | `launcher/LauncherHome.kt`, `launcher/AppDrawer.kt` |

## Results
- Live P4 on made-up chats (6/6): Peggy (her lines only) → "See Peggy" Wed 09:00; Peggy with his line → "Pass by for breakfast" Wed 09:00; Kevin "kesho … saa kumi na mbili" → Wed 18:00; Angie → "Lunch at Cafe Deli" Thu 13:00; Tom's unanswered "uko na time kesho?" → nothing (model guessed 16:00 from the timestamp, Python refused); Mum's news → nothing.
- Tests: Android 954 pass (new `ChatPlansTest`); server `test_message_plans.py` 7 pass.
- EmbeddingGemma (research thread's request): 121/148 at 768 dims, 117/148 at 256, below the char n-gram head's 126; kept on the Dell for memory search only.

## Not yet driven on the phone
The build with these changes, the catch-up reading Peggy's thread, the task sheet's source line, WhatsApp send capture (needs Brian to turn on the hands service and "Allow restricted settings").

## Open
- Reading the bubbles of an open WhatsApp chat (approved; not built — send capture first).
- Typing in the HOME search still ~55–60% late frames on the device before this build; to re-measure.
