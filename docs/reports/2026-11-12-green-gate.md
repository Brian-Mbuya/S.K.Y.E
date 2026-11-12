# Milestone 0 — the gate goes green (12 Nov 2026) 🚦

Written for ChatGPT's review. Branch **`integration-2026-11-12`**. **No APK was built or installed, nothing was
deployed, the Dell was not restarted.** The phone still runs 0.2.local.609.

## Why

Every CI run since 29 Oct had failed (60 in a row). Builds 595 to 609 were installed on red. A gate that is always
red hides new faults, and it was hiding some (below).

## What is on this branch

`origin/home-body-onescreen` (b1574d8) with three branches merged, none of them changed or discarded:

| Merged | What it brings |
|---|---|
| `week-review-2026-11-11` (f328c73) | The week's graded report |
| `fixes-2026-11-12` (af83807) | Gym HIGH not URGENT, AT_GYM, the gym and class latches (unit-tested, **not device-verified**) |
| `review-2026-11-12` (be00d12) | The review plan, the full analysis, the blueprint |

All three merged with no conflict (they touch different files).

## What was wrong, and the fix

### 1. Phone: `AnnouncedTest` failed only on CI 🕗

"An extra class announced for a unit with no row that day becomes a block" expected 08:00 and got 11:00.
`ClassChanges.resolve` gives a unit with no timetable row the **phone's own time zone**, which is right on the
phone. The test asked in Africa/Nairobi, so it passed on the Dell (EAT) and failed on every CI runner (UTC).
**Fix: the test asks in the phone's own zone.** No production code changed. Nothing on his phone was affected by
this one.

### 2. Server: 180 lint errors, all in code added since 29 Oct 🧹

179 lines over 100 columns (films, `knowledge_terms`, their tests and eval, two migrations) and one unsorted
import in `app/main.py`.

- `ruff format` and `ruff check --fix` for what they can do.
- Comment and docstring lines rewrapped by a script.
- Eleven code lines fixed by hand (strings split by implicit concatenation, so the text is identical).
- The two film prompts (`SYSTEM`, `PITCH` in `app/films/judge.py`) are **not reworded or rewrapped**: they carry
  `# noqa: E501` so the model sees the same bytes as before.

**Proof nothing else moved:** every changed file was parsed before and after, docstrings dropped, and the syntax
trees compared. All identical, except `app/main.py`, where two imports changed order.

### 3. What the red lint was hiding: 4 type errors 🫣

The CI job stops at the first failing step, so mypy and pytest **had not run on the server for two weeks**.

| Where | Error | Fix |
|---|---|---|
| `app/films/slate.py` `taste()` | A `Counter[str]` (integers) holding fractional weights | A `defaultdict(float)`; same sums |
| `app/films/judge.py` | `page` had no type | `dict[str, Any]` |
| `app/films/catalog.py` | `update(FilmTitle.__table__)` typed as `FromClause` | `# type: ignore[arg-type]`; kept on the table on purpose, so the bulk update with bound parameters is unchanged |

## Results

| Check | Where it ran | Result |
|---|---|---|
| `ruff check .` | Throwaway container from the server image | ✅ All checks passed |
| `ruff format --check .` | Same | ✅ 371 files formatted |
| `mypy app` | Same | ✅ no issues in 169 files |
| `pytest -q` | Same | 🟡 1,106 passed, 9 skipped, **3 failed for local reasons only** (next line) |
| Phone `testDebugUnitTest`, JVM forced to UTC | The Dell | ✅ BUILD SUCCESSFUL |
| GitHub Actions on this branch | CI | ✅ green |

The 3 local server failures are not real: two compare a frozen hash with a file that Windows checked out with
CRLF line endings (the committed files' hashes match their manifests: `6886c0c5…`, `6bbcbc5d…`), and one reads a
Kotlin file from a folder the throwaway container did not have mounted. CI on Linux is the judge for these.

## CI

**Green.** Run 43188987737 on `integration-2026-11-12` at 96efea5: server ✅ (lint, format, types, tests), android ✅
(assemble, unit tests, device tests compile). It is the first passing run since 29 Oct. The three server tests that
failed on the Dell passed on CI, as expected. The phone suite also passed on the Dell with the JVM forced to UTC.

## Not done, on purpose

- No APK, no install, no manifest change. Milestone 1 (battery and presence) is next and needs Brian's go.
- The latches from `fixes-2026-11-12` still have no unit test (they read Room). That seam belongs to milestone 2.
- 6 deprecation warnings (`HTTP_422_UNPROCESSABLE_ENTITY`) left alone.

## Rule from here

No APK is built from a commit whose CI is red.
