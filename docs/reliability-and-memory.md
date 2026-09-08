# Chat reliability and persistent memory

Written 2026-09-08, after both issues were fixed and acceptance-tested against
the live stack. Phase 5 benchmark tuning and Phase 6 were held until this was
done.

---

## 1. Why replies were failing

### What the logs actually showed

The message `"I didn't manage a reply that time — please try again"` was
returned with **HTTP 200 and no log line at all**. That is why the same bug
survived three attempts to find it: from the outside a failed turn and a
successful one were indistinguishable, and nothing recorded which stage broke.

Turning on turn tracing produced the sequence in one turn:

| round | tool called | context size |
|------:|-------------|-------------:|
| 1 | `search_my_material` | 8,252 tokens |
| 2 | `search_my_material` (same query) | 13,900 |
| 3 | `search_my_material` (same query) | 19,400 |
| 4 | `search_my_material` (same query) | 24,100 |
| 5 | `search_my_material` (same query) | 29,096 |
| 6 | — rounds exhausted — | — |

One of those calls took **60,126 ms**. After the sixth round the loop stopped
having anywhere to go, the final model response came back **empty**, and an
empty reply fell through to a generic fallback string.

### The exact failure mode

Not a timeout, not an upstream 5xx, not a parse error, not the client
disconnecting — all of which were checked and ruled out. It was:

> the model re-issuing an identical tool call every round until the round budget
> ran out, then returning nothing, and an empty reply being silently converted
> into a friendly sentence with a 200 status.

This is why raising a timeout would have changed nothing. The turn was not
slow because of the network; it was slow because it did the same work five
times, and it failed because running out of rounds had no defined outcome.

### What changed

**`server/app/chat.py`**

- Identical tool calls are answered from the first result. A repeat gets
  `already_called` back with the original payload rather than re-running, so the
  context stops growing and the model is nudged to answer.
- Running out of rounds is now a defined outcome: one final model call is made
  **with the tool list removed**, forcing an answer from what was gathered. The
  20-second `rounds=6` turn visible in today's production logs is this path
  working.
- An empty reply no longer produces a vague apology. It says what happened and
  that the message was kept.
- The fallback is unreachable until the failure is recorded — see below.

**`server/app/observability.py`** (new)

Every turn gets a request id (a `ContextVar`, so it flows through without being
threaded manually) and one structured line whether it succeeded or not:

```
turn request_id=59fc73c1b8a8 conversation_id=3b5604f7… user=f3fe5a51a2
    stage=persist_reply outcome=ok model=gemini-3.8-flash rounds=5
    tool_calls=5 tool_errors=1 total_ms=27659 model_ms=26447 tool_ms=70
```

`stage` is set as the turn advances (`load_conversation` → `persist_user_turn` →
`build_context` → `model_round_N` → `persist_reply`), so a failed turn says
where it died. On failure the line also carries `error_type` and a truncated
message.

**Nothing sensitive is logged.** The user id is a SHA-256 prefix
(`user=f3fe5a51a2`), never the raw id; no tokens, no message bodies, no document
text — stages, counts and durations only.

### The user's message now survives the failure

It used to be written in the same transaction as the reply, so a failure rolled
it away and there was nothing left to retry. Now it is **committed before the
model runs** and marked `failed` (with the error) rather than deleted. The 502
carries what a retry needs:

```json
{"detail": {"message": "I couldn't reach the model for that one. Your message is saved.",
            "ref": "0860596e904c", "conversation_id": "…", "retry_of": "…"}}
```

`ref` is the log correlation id. The exception class never reaches the screen.

---

## 2. Why the conversation was forgotten

### The mechanism

Nothing persisted the *thread*. Messages were stored, but context for each turn
was assembled from whatever the process happened to be holding, so a restart —
or simply a new session — started from nothing.

Your own example is the clearest statement of the problem: after defining
a160–a171, completing a160–a165 and asking to continue with a166–a168 under the
same rules, the answer was that the case definitions were gone. The *task* had
only ever existed in a context window.

### The fix, and why working memory is not a summary

Four kinds of memory, deliberately kept separate:

| kind | where it lives | lifetime |
|---|---|---|
| academic | `units`, `class_slots`, `assessments` | the semester |
| conversation | `messages` + `conversation_summary` | the conversation |
| **working** | `conversation_working_memory` | the current task |
| retrieval | `document_chunks` | per question |

Working memory is **columns, not prose**: `current_objective`,
`active_workflow`, `current_step`, `last_completed_step`, `next_expected_step`,
`entities`, `constraints`, `referenced_documents`.

That distinction is the whole point. Ask a model to summarise *"completed
a160–a165, next a166–a168, Study corpus only"* and you get something that reads
well and has dropped the only part that mattered. Identifiers are copied
verbatim into columns; the rolling summary handles the discursive remainder.

Two rules protect it:

- **Merge, never replace.** A turn that says nothing about the objective cannot
  clear it. This is exactly how "continue" stops working.
- **Never trimmed.** Context assembly trims the raw transcript to fit the token
  budget; the working-memory block is always kept
  (`server/app/memory/conversation.py:188`).

### Context reconstruction

Each turn is rebuilt from storage rather than accumulated in memory:

```
system instructions
  + rolling summary of older messages
  + working memory block          <- never trimmed
  + last 12 raw messages          <- trimmed to fit
  + retrieved document evidence
  + the current message
```

Budget: **6,000 tokens** for the reconstructed part, against the 30,000-token
context that caused the original failure. Full lifetime history is never sent.
Messages marked `failed` are excluded, so an unanswered message does not read as
part of the conversation.

### Schema

Migration `0017_conversation_memory` — applied to the live database, verified
at `0017_memory`.

| table | purpose |
|---|---|
| `conversations` | + `updated_at`, `archived_at` (title already existed) |
| `messages` | + `status` (`pending`/`complete`/`failed`), `error`, `request_id` |
| `conversation_working_memory` | the structured current task |
| `conversation_summary` | rolling summary + `covered_through_message_id` |

Existing tables were extended rather than duplicated. **PostgreSQL only** — no
Redis, no vector-memory framework, no agent-memory library. Nothing measured
here needs one.

---

## 3. Durable memory was leaking task state

Found by acceptance test F rather than by inspection: a brand-new chat opened by
recalling a job that had finished hours earlier.

The cause was durable memory storing *what we were doing right now* — "Brian is
currently verifying cases a160–a171, having completed a160–a165". Permanently.
Recall returns five memories per turn, so a stale task followed the user into
every future conversation and spent part of the budget doing it.

Three changes:

1. **Classified at write time.** Extraction now labels each fact `fact` or
   `task`; `task` is declined, because the conversation already remembers it.
2. **Filtered at recall.** `recall_context` only ever returns `kind = "fact"`.
   Deterministic, so a mislabelled row still cannot leak.
3. **Restatements merge.** An `ADD` that restates an existing memory supersedes
   it instead of piling up beside it, keeping the newer wording and the higher
   importance. The check is text containment *or* embedding cosine, so it works
   even when embeddings are unavailable.

A related limitation was fixed at the same time: extraction was only ever shown
the ten *most recently accessed* memories, so once the store passed ten rows the
memory that needed updating could be invisible and the only available move was
to add a near-copy. It is now shown the ten most *similar* to the turn.

`scripts/compact_memories.py` applies both rules to the backlog. Run against the
live database it relabelled four rows, including one that was actively wrong
("Brian's current date is Saturday, September 5, 2026"). Nothing is deleted:
retiring sets `valid_to`, relabelling sets `kind`, both reversible.

**A correction to something I said earlier in this work:** I initially reported
that seven near-copies of one fact were live in the database. That was wrong —
six of the seven had already been correctly superseded by `UPDATE` operations,
and only one was live. The store's versioning was working. The genuine defect
was the transient-task storage described above, not duplicate accumulation.

---

## 4. Android

- The conversation id is persisted in `DataStore`, so it survives process death.
- On launch the app reopens the last conversation from the server, **then**
  decides whether to greet. Someone midway through setting up their semester is
  no longer greeted as though they had just arrived.
- A **Chats** button lists past conversations; ones with unfinished work are
  marked, since that is usually the reason to go back to one.
- A failed reply leaves the message on screen with **Retry**, which resends the
  stored row (`retry_of`) into the same conversation. No duplicate message, no
  new conversation.
- **+ New chat** is the only thing that starts fresh context, and it clears the
  persisted pointer.
- The user sees one sentence on failure. Stack traces stay in the log.

---

## 5. Tests

**314 server tests pass**; ruff and mypy clean across 72 source files.

`tests/test_chat_reliability.py` (13) — trivial / one-tool / multi-tool turns;
repeated tool call answered from the first result; round exhaustion still
answering; empty reply messaging; provider failure preserving the user message;
502 carrying retry ids without the exception text; retry not duplicating;
cancelled client; trace fields; user reference never in the clear; tool
execution still passing through the policy engine.

`tests/test_conversation_memory.py` (15) — verbatim identifiers in the task
block; survival across a simulated restart; a turn that ignores the task not
erasing it; progress advancing without losing definitions; a failing memory
update leaving old state intact; bounded context; the task block surviving
transcript trimming; summarisation thresholds; new-chat isolation; failed
messages excluded from context; titles.

`tests/test_memory_hygiene.py` (12) — restatements merging; different facts
kept apart; importance not downgraded by a careless restatement; another user's
memory never merged into; the model being shown the memory it should update;
task state declined; recall never surfacing task memories.

### Acceptance tests against the live stack — 8/8

| | test | result |
|---|---|---|
| A | fact from an earlier turn recalled | pass |
| B | same fact after a container restart | pass |
| C | "continue" resumes a166–a168 after a restart | pass |
| D | transcript persisted and reloadable | pass |
| E | trivial follow-up after a tool-heavy turn, ×3 | pass |
| F | new chat does not inherit the old one's task | pass |
| F2 | new conversation has only its own transcript | pass |
| — | history list populated and titled | pass |

C is the original complaint, reproduced and fixed: the task was defined, the
`server` container was restarted mid-conversation, and "Continue." came back
naming a166–a168 and the Study-corpus-only constraint.

---

## 6. Limitations

- **Android behaviour is not covered by automated tests.** The project has no
  Android test source set, and adding one was outside this change. The app
  compiles and `assembleDebug` passes; history, reopen and Retry need
  confirming on the device. The server contract behind each is tested.
- **F needed its criterion corrected mid-flight.** As first written it asserted
  a new chat could not recall the user's saved test phrase — but durable facts
  crossing conversations is the intended M3 behaviour, and conflating it with
  task state made the test wrong. It now checks the transcript and the task,
  which is what isolation means. The failure it exposed was real and was fixed
  rather than asserted away.
- **The `task`/`fact` split is a model judgement**, with a deterministic filter
  behind it. A misjudged `fact` is recoverable via `--relabel`; a misjudged
  `task` is dropped. Given the alternative was a permanent stale task in every
  conversation, dropping is the safer error.
- **Working memory extraction runs on every turn** (one cheap model call, out of
  band). It cannot delay or break a reply, but it costs a call per turn.
- **Summarisation is triggered by message count, not tokens.** Adequate for one
  user; a very long single message could still skew the budget.
- **CI was not confirmed green from this session** — `gh` is not authenticated
  here. The push succeeded; the run needs checking.

---

## 7. What is now unblocked

Both issues are fixed and acceptance-tested, so Phase 5 closure and Phase 6 can
resume. Phase 5 still needs the two things it was already waiting on: the
a160–a171 cases do not exist in the repository and cannot be fabricated, and the
citation metric needs `expected_documents` widened for facts that legitimately
appear in several COSC 434 sittings.
