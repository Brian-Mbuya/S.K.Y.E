# Skye

**An Android assistant that learns your day, your money and your body from your own phone, and tells you only what matters.**

Built by [Brian Mbuya](https://github.com/Brian-Mbuya), Computer Science, Chuka University (Kenya), as a final-year project.

<p align="center"><img src="docs/readme/skye-demo.gif" width="300" alt="Skye: Home, telling Skye a deadline, Tasks, Money and Body, with made-up demo data"></p>

<p>
  <img src="docs/readme/home-light.png" width="220" alt="Home: Skye is learning, day 1">
  <img src="docs/readme/money-light.png" width="220" alt="Money: KSh 629 a day until the next money">
  <img src="docs/readme/home-dark.png" width="220" alt="Home in the dark theme">
</p>

## What it does

- **Money that knows when you'll be broke.** Skye reads your M-Pesa alerts (never your SMS inbox, PIN or bank login), learns what a normal day costs you, works out what to save from what came in, and after a big day says what is feasible until the next money: *"KSh 172 a day until Saturday."* If it won't last, it says *"Prepare to be broke by Wednesday"*, early.
- **Your day, adapted.** Classes from your calendar and class WhatsApp groups (moves, cancellations, room changes read into what they change for you), tasks, deadlines, and a plan that moves when you do.
- **Your body.** Steps and sleep from the phone alone or any watch through Health Connect.
- **Quiet by design.** The first week it watches and learns. After that, one interrupt policy decides when it is worth speaking, and learns from what you ignore.
- **Light and dark.** Light by default; a dark "HUD" look one tap away.

## Private by design

Everything is read and kept **on the phone**. There are no accounts and no ads, and nothing is uploaded unless you link your own home server. Messages are read where they arrive; Skye never asks for your M-Pesa PIN, bank details or SMS inbox.

## How it works

```text
SENSORS → LOCAL STORAGE → CONTEXT → PREDICTION → RELEVANCE → ATTENTION POLICY
  → INTERVENTION → SURFACE → YOUR RESPONSE → LEARNING      deterministic, always on

SMALL ON-PHONE MODEL → READING → PROPOSAL → DETERMINISTIC EXECUTOR
                                                            optional, never acts alone
```

- **Android** (Kotlin, Jetpack Compose, Room, WorkManager): a launcher with four pages, BODY · HOME · TASKS · MONEY. Every decision that a person waits on is plain code you can test; a small on-phone model (Gemma, via LiteRT-LM) only labels messages the rules cannot place.
- **Optional home server** (Python 3.12, FastAPI, Postgres + pgvector, a local model on a GPU through Ollama): a second reader and a teacher for the phone's model. Skye works fully without it.
- **Tests:** about 1,280 JVM tests on the phone side, including whole simulated days through the real context engine, and a pytest suite on the server.

## Try it

Download the APK from [Releases](https://github.com/Brian-Mbuya/S.K.Y.E/releases) (Android 8+, arm64), allow "install unknown apps", and open Skye. Setup takes four screens.

Build it yourself:

```bash
cd android
./gradlew :app:assembleRelease
```

Leave `JARVIS_SERVER_URL` unset for a phone-only build; set it to your own server's address to link one.

## Status

A working beta used daily by its author since September 2026. Known limits: class-group reading is tuned on Kenyan university groups (English, Swahili and Sheng), the watch face features support oraimo watches only, and the on-phone model needs an arm64 phone.

Design history and decisions live in [`docs/`](docs/) and [`docs/adr/`](docs/adr/); every change carries a report in [`docs/reports/`](docs/reports/).

## Contact

Brian Mbuya, open to internships and junior roles in Android, backend or applied ML. Reach me through [GitHub](https://github.com/Brian-Mbuya).

## License

MIT, see [LICENSE](LICENSE). The bundled fonts keep their own SIL Open Font License.
