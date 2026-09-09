# 0009 — Execution lanes and durable command jobs

**Status:** accepted
**Date:** 2026-09-09
**Supersedes:** nothing. **Amends:** nothing.

## Context

Jarvis has one request shape for every kind of work: an HTTP turn that must
finish before the client gives up. That single shape is wrong at both ends, and
the measurements say so.

### What was measured

Recorded from `TurnTrace` and from the P0.1 profiling pass, before any of this
was built:

| Observation | Evidence |
|---|---|
| A trivial question took ~20 s | "What time is my next class?" — one indexed row — round-tripped an embedding call, a hybrid search, and **two** model calls |
| Deterministic questions paid for semantic retrieval | every turn called `recall_context`, which embeds the query over the network, before the model was asked anything |
| Every model call carried the whole tool surface | ~58 schemas on each of two round trips, for a question answerable by one tool |
| The expensive part was invisible | `TurnTrace` recorded `model_ms` and `tool_ms` and nothing before the first token; retrieval and context-building did not appear anywhere |
| Long work has no home | a turn that legitimately needs several minutes hits the client timeout and produces "I did not complete that message in time — retry", losing the work already done |

The first four were addressed by the deterministic router (`app/fastpath.py`)
and by adding `retrieval_ms` / `context_ms` / `fast_path` to the trace. **The
fifth is what this ADR is about**, and it is not the same problem: making
lookups fast does nothing for work that is genuinely long, and the obvious
"fix" — lower the reasoning effort, shorten the timeouts, push everything
through the router — trades a slow assistant for a shallow one.

### The failure this deletes

A request that exceeds the interactive lifetime currently fails in the worst
available way: the user's message is saved, the model work is thrown away, and
the reply is an instruction to try again. Nothing records what was already
done, so the retry pays for all of it a second time — and any side effect the
first attempt completed happens twice.

## Decision

**Four execution lanes, chosen from evidence rather than prediction, with the
long one backed by a durable job row in Postgres.**

| Lane | Entered when | Behaviour |
|---|---|---|
| Fast deterministic | `fastpath.match` recognises the message | no embedding, no broad retrieval, one tool schema, still through `execute_tool` |
| Standard interactive | default | normal context and retrieval, deadline tracked throughout |
| Durable long-running | the deadline budget cannot cover the next step | persist the job, acknowledge, continue in the worker |
| Approval-required | a tool parks a `PendingAction` | the job waits; approving resumes *that* job |

**Lane selection costs no extra model call.** The fast lane comes from the
existing conservative router. Every other message *starts* interactive and is
escalated by evidence: either the first planning decision selected a tool whose
registry metadata says it cannot finish inside the remaining budget, or the
budget ran down during the loop. Escalation is a measurement, not a guess — so
a compound request can never be mistaken for a lookup, and a hard request is
never pre-emptively downgraded to a cheap one.

**Reasoning effort is not reduced anywhere.** The durable lane exists precisely
so that difficult work can take the time it needs at full effort.

### Why this complies with N8

N8 forbids Redis, Kafka, Kubernetes, microservices, a dedicated vector database
or an agent framework without a measured requirement. **None of them is
introduced.** The durable lane is built from what already exists:

- **Queue** — a Postgres table (`command_jobs`), claimed with a guarded
  `UPDATE`. One user, at most a handful of concurrent jobs; a broker would be
  infrastructure bought for a workload that is measured in single digits.
- **Worker** — the existing in-process `AsyncIOScheduler`
  (`app/scheduling/scheduler.py`), which already runs the reminder tick. The
  job tick is a *separate* scheduler job for the same reason the proactive tick
  is: a failure in one must never stop reminders firing (N9).
- **Job pattern** — generalised from `ingestion_jobs`, which has been resumable
  and idempotent since Phase 4. The rule it taught — *retrying a stage must not
  duplicate its effects* — is carried over as an explicit side-effect ledger
  rather than left to convention.
- **Enforcement** — unchanged. Every tool call in a job goes through
  `execute_tool`, so the risk tier, the audit row and the trust context apply
  exactly as they do in a chat turn.

The measured requirement for a *durable* store is the fifth row of the table
above: without persistence there is no way to survive the request ending, and
the request ending is the whole problem. The measured requirement for a
*broker* does not exist, so no broker is added.

### Deadlines belong to the orchestrator, not the planner (N6)

The word "deadline" now appears in two unrelated places, and conflating them
would be a real bug. The **request orchestrator's** deadline is how much
wall-clock time an HTTP turn has left before the client gives up. The
**academic planner** owns the learner's timetable, free windows and study
schedule, and nothing here touches it. No lane decision reads or writes a
study block, and no planner code consults an execution budget.

### What is persisted

`command_jobs` carries the originating user and conversation, the original
request, the chosen lane and *why* it was chosen, the reasoning role, the plan
and current step, the completed steps, the resume checkpoint, retry state,
progress history, deadline timestamps, an actionable failure reason, and the
final result with its delivery status. Every row is owner-scoped, and so is
every endpoint that reads one.

Completed consequential calls are recorded in `job_side_effects`, unique on
`(job_id, idempotency_key)`. A retry that reaches an already-recorded key
returns the stored outcome instead of calling the tool again. This is what
makes "never repeat a completed side effect" a property of the schema rather
than a hope about control flow.

### Progress

The live progress channel from P0.1c is reused rather than duplicated. An
interactive turn's progress stays bounded and in memory — it dies with the
request, which is correct, because the request is what it describes. A job's
progress is **persisted on the job row**, because a job outlives every process
that observes it. Both publish a stage when it *begins*; a line written after
the step returns is a receipt, not progress. A failure to read progress never
fails the underlying work.

## Consequences

**Good.** Long work stops being a timeout. A restart of the API or the worker
no longer destroys work in flight. Approval stops rebuilding intent from chat
history: the job is the intent, and approving resumes it. The trace finally
distinguishes "slow because retrieval" from "slow because six tools" from
"slow because the model is thinking".

**Costs.** One more table, one more scheduler job, and a resume path that must
be kept honest — a checkpoint that lies is worse than no checkpoint. Job state
is only as good as the tests that restart things, so the restart and
idempotency cases are tested directly rather than reasoned about.

**Not built.** No priority queue, no fan-out, no distributed workers, no
scheduling of jobs against the user's calendar. A single worker draining a
single table is sufficient for one user and is what the evidence supports.

## Evidence

- `TurnTrace` fields `retrieval_ms`, `context_ms`, `model_ms`, `tool_ms`,
  `fast_path` — the per-stage timings this decision was made from.
- `app/fastpath.py` — the ten deterministic routes, and the conservative
  refusal (length cap, conjunction disqualification, whole-message anchoring)
  that keeps compound requests out of the fast lane.
- `ingestion_jobs` (migration 0012 onward) — the resumable, idempotent job
  pattern generalised here.
- `docs/adr/0007-autonomy-stack.md` — the standing rule that infrastructure is
  adopted only against a measurement. Applied here to *decline* a broker.
