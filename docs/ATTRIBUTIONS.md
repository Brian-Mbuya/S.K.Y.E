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
