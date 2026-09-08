# 0008. Jarvis knows what it is, and why it believes things

Date: 2026-09-08
Status: accepted
Supplements: ADR 0007 (autonomy stack)

## Context

ADR 0007 fixed the order: autobiography before self-modification. Stage 7A gave
Jarvis its conversation log. Two gaps remained, and a second research pass named
both.

**It did not know itself.** "What version are you?", "can you read my
notifications?", "what did I add to you yesterday?", "why can't you do X?" were
all answered from the system prompt — which is to say, invented. The prompt said
"you can save notes"; nothing checked whether the tool was still registered. A
capability list written in prose is a list of things that were true once.

**It could not defend a claim.** The prompt already required Jarvis to name its
source when asked, and for the current turn it could. For a durable fact it
could not: `memories` carried at most one `source_message_id`, nothing resolved
it back to the words that produced it, and every supersession dropped it. So
"where did you get that?" was satisfiable in principle and not in practice.

The second research pass put this exactly right, and it is the sentence this ADR
is built around:

> The important field is not actually `embedding`. It is `memory_source`.

An embedding decides what gets *retrieved*. Provenance decides whether a claim
can be *defended*. Only one of those is load-bearing when the user says "no I
didn't".

## Decision

Four tables (migration `0022_self`), and a rule about who may write them.

| Table | Written by | Never written by |
|---|---|---|
| `capabilities` | a sync from the live tool registry | the model, or a human by hand |
| `system_changes` | `git log`, parsed and classified | the model |
| `deployments` | whatever performed the deploy | the model |
| `memory_sources` | the memory write paths, at write time | the model, after the fact |

**Capabilities are derived, never authored.** `sync_capabilities` reads
`REGISTRY` and writes one row per tool, carrying the tool's real risk tier from
its policy — so the capability list cannot claim a tool is safer than the
executor treats it. A tool that disappears gets `removed_at` rather than being
deleted, because "could you do that in March?" needs to keep an answer. Every
self-knowledge tool is READ: Jarvis may look itself up, and an assistant that
could edit its own capability list could tell you it can do things it cannot.

**Change history comes from git, and is classified onto ADR 0007's autonomy
table.** Every commit is filed as `docs` / `tests` / `app` / `planner` /
`memory` / `brain` / `android` / `migration` / `ci` / `infra` / `security` /
`self_dev`, and stamped with what that class would be permitted:
`auto` / `review` / `human` / `never`. A commit takes the class of the riskiest
thing it touches — auth plus docs is an auth change — and anything touching a
secrets-shaped filename is `security` whatever else it is.

Nothing in that grants any autonomy; self-development is not built. Recording it
now means **the policy accumulates a history to be judged against before it is
ever enforced**. "How many of the last hundred commits would this have let
Jarvis merge on its own?" should be a query answered with real numbers, not a
question first asked on the day it matters. Run against this repository's actual
history, the classifier files the planner commit as `migration/human` (it
carried a migration) and the recall commit as `memory/review` — conservative in
both cases, which is the right direction to be wrong in.

**Provenance is recorded at write time, with a relation.** A link carries
`source_type`, `source_id`, `source_time` and a `relation`:

- `stated` — the user said it, in so many words (the `remember` tool)
- `extracted` — a model inferred it from a turn (background extraction)
- `derived` — computed from other memories

That distinction is the point. A fact inferred from a conversation must not
later be defended as though it were a direct quote, and the prompt now says so.

**Supersession carries evidence forward.** When a fact is restated or updated,
the replacement inherits the old row's sources *and* gains the new turn. Without
this, every supersession quietly launders a sourced claim into an unsourced one,
and the store gets less defensible the longer it is used. "I live in Embu" →
"I've moved to Nairobi" ends with the current belief supported by both turns and
the superseded row keeping its own.

**Provenance is best-effort, like embedding.** A tool call with no turn behind
it still stores the memory. Losing the row to protect the footnote would be the
wrong trade.

**`why_do_you_believe` returns `traceable: false` rather than a story.** A
memory with no recorded origin is a real answer — "I have this written down but
not where it came from" — and a different one from a plausible invention.

### Deliberately not built

- **A `known_limitations` table.** The report suggests one. A limitations table
  nobody populates is worse than nothing, because its emptiness reads as "no
  limitations". The absence of a capability *is* the limitation, and
  `get_capability` says so when it finds nothing.
- **Git invoked from inside the app.** The container has no repository, and the
  assistant must not reach a shell to write its own history.
  `scripts/ingest_system_changes.py` runs git; the app only parses text.
- **River, Vowpal Wabbit, and anything else from 7E.** Out of scope here.

## Consequences

- `search_system_changes` shares `resolve_range` with `recall_conversations`, so
  "what changed yesterday" and "what did we talk about yesterday" resolve the
  same window, in the same timezone, by the same code.
- Deploying now has a step: run `scripts/ingest_system_changes.py`. Skipping it
  is visible rather than silent — `get_self_state` reports
  `history_ingested: false`, and the prompt requires Jarvis to say so instead of
  reporting that nothing changed.
- `deployments.rollback_target` exists because the Dell is the only host and is
  unreliable (N7). A deploy with no recorded way back is a deploy that can end
  the assistant.
- ADR 0007's autonomy table now has an implementation (`self_knowledge/changes.py`)
  and a test asserting its one absolute: `self_dev` is `never`.

## Evidence

- `memories.source_message_id` existed from M3 and was never resolved back to
  message text by any read path; the prompt's "name the source" rule was
  therefore unenforceable for durable facts.
- Classifier run over this repository's real history: 8 of 8 recent commits
  classified, with mixed-content commits taking the riskier class.
- Suite green at 449 (ruff, mypy, pytest); migration `0022_self` generates
  cleanly against Postgres.
