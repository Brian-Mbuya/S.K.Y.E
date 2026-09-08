# 0007. What "autonomous Jarvis" actually buys, and which repos we take

Date: 2026-09-08
Status: accepted

## Context

The brief is that Jarvis should be autonomous: he should hold a continuous
account of his own life with Brian, notice context without being asked, learn
which of his interventions were worth making, and eventually change his own code
rather than waiting for a hand on the keyboard. A research paper accompanying the
brief proposes a stack — Supabase, Graphiti, Letta, Mem0, ActivityWatch, Home
Assistant, River, Vowpal Wabbit, ECC — and an order of construction.

Its central argument is right, and it is the reason this ADR exists rather than a
pile of dependencies: **fix the autobiography before granting write access.** An
agent that can edit its own source but cannot say what was discussed yesterday,
cannot list what changed in itself last week, and cannot tell whether last
month's change made it better is not self-improving. It is an LLM with commit
rights.

The rest of the paper needs translating, because it was written against an
architecture this repository abandoned in ADR 0002 and against constraints the
Dell does not have.

### What was already true when the paper was written

- Every turn is already persisted. `messages` carries `created_at`, `role`,
  `status` and `request_id`, written *before* the model runs.
- Hybrid retrieval already exists: Postgres FTS + pgvector fused with Reciprocal
  Rank Fusion (`app/retrieval/service.py`). The paper recommends adopting this
  from Supabase; it is shipped, locally, and under test.
- `memories` already carries `valid_from` / `valid_to`, so a superseded fact is
  invalidated rather than destroyed — the temporal property the paper wants a
  graph database for.
- CI already runs ruff, mypy and ~390 tests on every push. This matters more than
  any of the repos below: it is the gate a self-modifying agent has to pass.

So the failure in the screenshot — "I don't have an authoritative record of what
we discussed yesterday" — was never a missing database, a missing embedding, or a
missing graph. **There was no tool that could read the message log.** The model
was answering honestly about a capability it did not have, and the system prompt
told it to. That is a tool, not a platform.

## Decision

### Adopt

| Component | Role | Why |
|---|---|---|
| **Local Postgres** (already) | Canonical ledger | ADR 0002. Everything the paper attributes to Supabase, minus the external dependency. |
| **Postgres FTS + pgvector + RRF** (already) | Hybrid retrieval | Already built and evaluated in Phase 5. |
| **`app/memory/recall.py`** (this ADR) | Temporal recall | Deterministic day/week/month resolution over `messages`, in the user's timezone. No LLM in the resolution path. |
| **River** (later, Stage 4) | Online prediction | 0.26.1, requires Python ≥3.11, pure-Python, no service. Fits the Dell exactly. |
| **Vowpal Wabbit** (later, Stage 5) | Intervention policy | 9.11.2, wheels for cp3.10–3.13. A contextual bandit over a small action set including `DO_NOTHING`. |
| **ECC's discipline, not its runtime** (Stage 6) | Self-development workflow | MIT-licensed. See below. |

### Reject, for now, with reasons

**Graphiti** — the paper's strongest recommendation, and the one that conflicts
most directly with this repository. It requires Neo4j, FalkorDB or Neptune;
CLAUDE.md's anti-goals say no graph database, and N8 says no new datastore
without a measured requirement written as an ADR first. It also costs one LLM
call per episode ingested, which on a personal event stream is a recurring bill
and a latency floor, and a second container's worth of RAM on an i3-8100 that
already hosts Postgres, FastAPI, a worker, MinIO and eventually Ollama.

The ROADMAP already recorded the correct answer under *Future — memory:
benchmark before adopting*, and this ADR does not overturn it: what Jarvis is
missing is **entity and relation tables with validity intervals — a migration,
not a platform.** Graphiti is reconsidered only if it beats that migration on a
benchmark built from real conversations. Its published LoCoMo / LongMemEval
numbers do not transfer: Jarvis's hardest memory questions are
academic-structural and live in SQL tables.

**Letta / Letta Code** — an excellent architecture to steal (persistent identity,
searchable prior conversations, git-tracked context) and a bad thing to run. It
is a second agent runtime underneath Jarvis, which is exactly what N8 forbids
without a measurement. The paper says the same thing and then keeps citing it;
we take the ideas.

**Mem0** — redundant against the memory layer that already exists, and the paper
itself ranks it below Graphiti for the temporal question. Nothing to adopt.

**Home Assistant Companion** — a whole home-automation platform installed to
obtain phone sensors we will write in Kotlin anyway. Keep it as a blueprint:
proof that the phone-as-sensor design is ordinary rather than exotic.

**ActivityWatch** — genuinely good, and genuinely for the laptop. There is no
laptop in scope. Revisit when there is.

**Accessibility-service screen scraping** — rejected permanently, not deferred.
Android's own documentation restricts accessibility services to assisting users
with disabilities, and the failure mode is that Jarvis silently reads every
private conversation on the device. Passive context (app name, duration,
notification metadata, place category, activity state) plus explicit
share-to-Jarvis covers the useful cases without it.

**READ_SMS for M-Pesa** — rejected as an architecture. The permission is
hard-restricted and Play policy limits it to default SMS/Phone/Assistant
handlers. Financial context arrives as a confidence-ranked estimate from
notifications, user-shared messages, or a manual figure — never as a balance
Jarvis states as fact.

### ECC specifically

ECC (`affaan-m/ECC`, MIT) is a collection of agent definitions, skills, hooks and
rules installed into a coding harness's config directory. It is not a library
Jarvis imports, and it is not a runtime. Its Gemini adapter is a minimal
project-local profile, well short of parity with its Claude Code support.

That does not make it useless — the planning/review/security workflows are worth
lifting — but it must not be mistaken for the thing that makes self-development
safe. **The gate is what makes it safe, and we already own the gate**: ruff,
mypy, the test suite, a git worktree, a health check, and a rollback SHA. ECC
would be one implementation of the worker inside that envelope. The worker
interface stays model-agnostic and the envelope is ours.

### The constitutional boundary

Self-development ships with an autonomy table, and the table itself is not
something Jarvis may edit. Enforced in CI, not in a prompt:

| Change | Autonomy |
|---|---|
| UI copy, spacing, isolated render bug, added tests | auto after the gate passes |
| Small deterministic helpers, docstrings | auto after the gate passes |
| Recommendation wording | auto, rate-limited |
| Recommendation algorithm, DB schema, memory extraction, Android permissions | proposal only — Brian merges |
| Auth, secrets, money, deleting history | human approval, always |
| The autonomy table, the test gate, the security gate, its own filesystem scope | **never self-approved** |

A self-change that passes the gate writes a `system_changes` row — commit SHA,
files, test counts, deploy time, health-check result, rollback SHA. That row is
what makes "why are you like this?" answerable two months later, and it is the
difference between self-improvement and self-editing.

### The honest limits

Recorded so they are not rediscovered in week nine.

- **The Dell is a single point of failure** (CLAUDE.md N7). An agent that deploys
  to itself on a box that loses power is one bad merge from a Jarvis that does
  not come back. Self-deploy therefore requires: last-known-good image, automatic
  rollback on failed health check, and the on-device reminder fallback that
  already exists. Nothing time-critical may depend on the server being up.
- **The self-development worker must never see real secrets.** It runs against a
  redacted env. A coding agent with the JWT signing key is a coding agent that
  can mint tokens.
- **This does not make Gemini autonomous.** The base model does not learn. The
  *system* grows: richer history, temporally accurate facts, adapted predictions,
  a learned policy about when to stay quiet, and a bounded ability to change its
  own code with evidence about whether that helped. That is worth building and it
  is not the same claim.
- **`DO_NOTHING` is a first-class action** in the bandit, and the deterministic
  planner outranks the learned policy in all cases (N6). Silence is the default
  output of an ambient assistant.

## Consequences

- Stage 1 of the autonomy work ships in this commit: `recall_conversations` and
  `list_conversation_days`, both READ tier, with the screenshot as a regression
  test in `tests/test_recall.py`.
- No new runtime dependency, no new container, and no new datastore is added by
  this decision. River and Vowpal Wabbit arrive later, each behind its own gate.
- The memory benchmark recorded in the ROADMAP is now a prerequisite, not a
  nice-to-have: it is what decides the Graphiti question, and it is what tells a
  self-modifying Jarvis whether a change to his memory made him better.
- The ordering is fixed and recorded in ROADMAP §Phase 7A–7F. Self-development is
  last, because everything before it is what makes the question "did that change
  actually improve me?" answerable.

## Evidence

- `app/retrieval/service.py:54` — RRF already implemented, so the paper's
  hybrid-search recommendation is already met locally.
- `models.py` — `messages.created_at` present since M0; `memories.valid_from` /
  `valid_to` present since M3. The data existed; the read path did not.
- Graphiti: Apache-2.0, backends Neo4j 5.26 / FalkorDB 1.1.2 / Neptune; one LLM
  call per episode for entity and edge extraction.
- ECC: MIT, 68 agents / 286 skills / hooks and rules; a configuration collection
  installed into a harness, not a runtime; Gemini support is a minimal profile.
- River 0.26.1 (`requires_python >= 3.11`) and vowpalwabbit 9.11.2 (cp310–cp313
  wheels, Linux x86_64) both install on the Dell's Python 3.12 without a service.
- CI: ruff + mypy + 387 tests green as of this commit.
