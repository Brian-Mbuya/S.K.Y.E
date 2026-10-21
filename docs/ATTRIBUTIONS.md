# Attributions

Third-party work this project depends on or learned from. Licence obligations
live here, not in commit messages.

## Bundled dependencies

Runtime and development dependencies are declared in `server/pyproject.toml`
(with `server/uv.lock`) and `android/gradle/libs.versions.toml`. Their licences
ship with the packages. Two are called out because they are algorithmic rather
than infrastructural:

| Project | Licence | Use |
|---|---|---|
| [FSRS](https://github.com/open-spaced-repetition) (`fsrs` / py-fsrs) | MIT | Spaced-repetition scheduling, used directly and pinned. The implementation version is recorded in the database alongside review state |
| [LiteLLM](https://github.com/BerriAI/litellm) | MIT | Provider seam for model calls |
| [Instructor](https://github.com/567-labs/instructor) | MIT | Structured output over Pydantic contracts |

## Bundled fonts (the Android app)

All are unmodified and ship inside the APK with their licence text
(`android/app/src/main/assets/licenses/`), as the SIL Open Font License 1.1
requires. None may be sold on its own; "Share" is a Reserved Font Name.

| Font | Licence | Use |
|---|---|---|
| [Barlow](https://github.com/jpt/barlow) — © 2017 The Barlow Project Authors | SIL OFL 1.1 | Words: everything he reads (`res/font/barlow_*.ttf`, roadmap M2, 2026-10-22) |
| [JetBrains Mono](https://github.com/JetBrains/JetBrainsMono) — © 2020 The JetBrains Mono Project Authors | SIL OFL 1.1 | Data: times, labels, counts (`res/font/jetbrains_mono_*.ttf`) |
| [Michroma](https://github.com/googlefonts/Michroma-font) — © 2011 The Michroma Project Authors | SIL OFL 1.1 | Display: page titles, course codes, hero numbers (`res/font/michroma_regular.ttf`) |
| [Chakra Petch](https://github.com/m4rc1e/Chakra-Petch) — © 2018 The Chakra Petch Project Authors | SIL OFL 1.1 | The watch face and the lock-screen picture only (`res/font/chakra_petch_{semibold,bold}.ttf`) |
| [Share Tech Mono](https://fonts.google.com/specimen/Share+Tech+Mono) — © 2012 Carrois Type Design, Ralph du Carrois | SIL OFL 1.1 | The watch face and the lock-screen picture only (`res/font/share_tech_mono_regular.ttf`) |

## Research and reference material

`ROADMAP.md` §9 lists reference repositories. **None of them are vendored in this
repository and no source from any of them has been copied.** If any is cloned
locally for study, it stays outside version control and the policy below applies.

| Source | Licence | Permitted use |
|---|---|---|
| Nūs | MIT | Workflow and prompt concepts may be reused **with attribution** |
| FSRS | MIT | Pinned implementation used directly (above) |
| StudySync | none identified | Reference only — read, learn, reimplement cleanly. No copied source, no copied assets |
| Student Reminder System | none identified | Reference only — same terms |
| RAG Academic Assistant | educational / as-is | Reference only — architecture, never source |

**Rule:** if it is ever unclear whether something is a copy, it is a copy.
Rewrite it.

## Cited research

Design choices that came from published work rather than taste:

- **Reciprocal Rank Fusion** for hybrid retrieval — Cormack, Clarke & Büttcher
  (2009). Fuses lexical and vector rankings without score calibration.
- **Implementation intentions** ("if X then study Y") in the planner — Gollwitzer
  & Sheeran's meta-analysis across ~94 tests, medium-to-large effect on goal
  attainment. The reason the planner optimises for adherence over optimality.
- **Generative-agent memory scoring** (recency + importance + relevance) —
  Park et al. (2023), mapped onto SQL columns and pgvector.

Citations are for provenance of an idea; no text or code from these works is
reproduced here.
