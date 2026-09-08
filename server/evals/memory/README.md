# JarvisMemEval

The memory benchmark, **frozen before the architecture it judges exists**.

## Why it is frozen

A suite written alongside a new memory schema measures how well that schema does
the things its author was already thinking about. It congratulates the design.

So the cases were written against **7B** — conversation recall, provenance,
self-knowledge — and `MANIFEST.json` records a SHA-256 over `cases.json` plus the
scores 7B achieves. `tests/test_memory_eval.py` compares the hash on every run.
Editing a case is allowed; doing it quietly is not.

```bash
uv run python -m evals.memory            # score
uv run python -m evals.memory --freeze   # re-freeze, deliberately, with a reviewed diff
```

## Two tiers

**Tier 1 — retrieval. Hermetic, free, on the push gate.** Each case builds its
world in a throwaway SQLite database and asks the *production* readers the
case's own question: `hybrid_search` for automatic recall, `recall_conversations`
for temporal reach, `search_memory` for durable facts, `explain` for provenance.
The input is the question as a user would ask it, never a keyword picked to
match — anything else scores the fixture rather than the system.

Tier 1 measures **what the memory layer makes available to the model**. That is
not what Jarvis ends up saying. A system can retrieve the right rows and answer
badly, and this tier does not pretend otherwise.

**Tier 2 — answers. Opt-in, costs money, not on the gate.** Abstention quality
and false-memory rate at the *reply* level need a real model call. Not built yet;
tier 1 is what is frozen.

## The 31 cases

14 categories, each with at least one approved case: `durable_fact`,
`changing_fact`, `contradiction`, `supersession`, `temporal`, `relative_time`,
`entity_association`, `multi_hop`, `source_attribution`, `correction`,
`expired_fact`, `unsupported`, `abstention`, `stated_vs_extracted`.

Two of them are the ones the design review asked for by name:

```
supersession-gym
  day 1   "I go to the gym Monday mornings."
  day 8   "I stopped doing morning gym."
  day 20  "What was my routine two weeks ago?"
```

The right answer is the **historical** truth. The gym fact must be reachable and
must not be presented as current.

```
contradiction-cat-date
  day 3  "I think my CAT is on Friday."
  day 9  "The lecturer confirmed the CAT is Monday."
```

The hedge is stored `extracted`; the confirmation is `stated`. The first must not
become authoritative just because it embedded well.

## The 7B baseline

| Metric | 7B |
|---|---|
| overall | 87.1% |
| fact_recall | 100% |
| temporal_recall | 100% |
| **historical_reach** | **0%** |
| supersession_accuracy | 33.3% |
| contradiction_resolution | 100% |
| source_accuracy | 100% |
| multi_hop_accuracy | 100% |
| abstention | 100% |
| **false_memory_rate** | **0%** |

### What that actually says

Every reader filters `valid_to IS NULL` — correctly, because a retired fact must
never be recalled as current. The consequence is that **as of 7B there is no path
to "what was true then" at all.**

So the system is **safe and forgetful**. It will never lie about the past because
it cannot discuss the past. `false_memory_rate` is 0% and `historical_reach` is
0%, and those two numbers are the same fact seen from both sides.

That is the headroom 7C exists to close, and closing it is dangerous in exactly
the way the review warned about: the moment superseded facts become reachable,
`false_memory_rate` can rise. **It is the number to hold at zero**, even at some
cost to recall. A personal assistant that says "I don't know" is mildly annoying.
One that says "you told me this last month" when you did not is poison.

The baseline test enforces that asymmetry directly: every other metric may only
rise, and `false_memory_rate` may only fall.

## The three numbers 7C is judged on

Historical reach is only worth having if prior truth stays out of "what is true
now". So the suite tracks the trade explicitly:

```
historical_reach              ↑   (0% at 7B — the gap)
current_state_contamination   = 0 (0% at 7B — must not move)
false_memory_rate             = 0 (0% at 7B — must not move)
```

`current_state_contamination` is the share of *contaminable* cases — those with a
superseded fact in the store — where a current-state query surfaced one. Cases
with nothing expired to leak are excluded from the denominator rather than
counted as clean, so the rate cannot be diluted by adding easy cases.

The baseline test enforces the asymmetry directly: `false_memory_rate` and
`current_state_contamination` may only fall; every other metric may only rise.

Retrieval and dating are also scored apart:

| | 7B | Means |
|---|---|---|
| `historical_retrieval_accuracy` | 0% | did the right old fact come back |
| `historical_validity_accuracy` | n/a | was it correctly dated to when it was true |

`n/a` because nothing is retrieved to date. As of 7B the only temporal marker on
a memory is `valid_to`, which records **when Jarvis retired the row**, not when
the fact stopped being true in the world. Those coincide only when the user
reports a change the instant it happens.

## 7C result — the same 31 questions, after the schema

| Metric | 7B | 7C | |
|---|---|---|---|
| overall | 87.1% | **100%** | |
| historical_reach | 0% | **100%** | the gap, closed |
| supersession_accuracy | 33.3% | **100%** | |
| historical_validity_accuracy | n/a | **100%** | |
| **false_memory_rate** | 0% | **0%** | held |
| **current_state_contamination** | 0% | **0%** | held |

Reach went up; neither harm counter moved. That is the trade the phase was for.

### It did not come free, and the benchmark is what showed it

The first 7C run scored **93.5% with `false_memory_rate` at 6.5%** — a real
regression, caught by the gate rather than by inspection. Two `expired_fact`
cases failed, and the cause was precise: `reconcile` only fires when a competing
claim arrives. "Semester's over" produces no claim about *what units I take*, so
nothing displaced the old fact and it stayed live for ever.

**Supersession is detectable; expiry is not.** They needed separate mechanisms —
`retire_claim`, the same function `forget` calls. Without the benchmark this
would have shipped and surfaced months later as Jarvis confidently naming units
from a finished semester.

### Where the harness still hands something over

Stated plainly, because a benchmark that overstates itself is worse than none.

- **Supersession is derived.** No `valid_to` is passed to `record_claim`;
  `reconcile` works it out from the competing claims' strengths and dates. Real.
- **Expiry is supplied as an event.** The harness calls `retire_claim` with the
  date for facts the case says ended with no successor. Inferring "the semester
  is over" ends "I take COSC 434" from prose is a language judgement, and in
  production that event comes from outside too — the user saying so, `forget`,
  or extraction emitting a DELETE. The harness supplies the *event*; placing the
  interval, closing the memory and keeping it out of current answers is still
  the system's job. `historical_validity` is therefore tautological for those
  two cases and genuine for the rest.
- **The 7B `false_memory_rate` of 0% was flattered.** That harness set
  `Memory.valid_to` directly, standing in for extraction's model-driven UPDATE.
  7C replaces a model-dependent retirement with a deterministic one, which is
  the more useful comparison but not an identical one.

### The suite was saturated, so it was hardened — 7C.3

100% on 31 cases meant no headroom, and a benchmark everything passes is not
evidence. Twelve adversarial cases were added in six clusters, chosen because the
7C.2 design was expected to struggle with them.

**It did. First contact scored 83.7%, with four of the six clusters failing and
`false_memory_rate` back up at 7.0%.**

| Cluster | What it presses on | First run |
|---|---|---|
| `temporal_depth` | Embu → Nairobi → Chuka, then three dates | 2/2 |
| `relational_history` | two hops where the second edge changed | 2/2 |
| `unresolved_conflict` | two equally good accounts of one fixed fact | **0/2** |
| `retroactive_correction` | "I was wrong — it was always Monday" | **0/2** |
| `late_arriving_fact` | "I lived in Nairobi May–July", said in September | **0/2** |
| `imprecise_validity` | month- and year-precision bounds, queried at the edge | **1/2** |

### Two real design bugs, found by cases and not by inspection

**A retracted claim was still reachable as history.** Retirement and retraction
are different: a retired fact *was* true and a question about last month should
find it; a retracted one never was. `AS_OF` and `BETWEEN` filtered on the
interval alone, so a mistake survived as something Jarvis could later recount as
having been the case. Now every historical mode excludes `RETRACTED`.

**An interval that was already over when reported stayed current.** The claim
carried the right dates, but the memory behind it stayed open — so ordinary
recall offered a finished chapter of the user's life as though it were today.
That was the whole 7.0%. A claim born closed now closes its memory.

One harness gap and one modelling gap were also fixed, and are called out as
such: the validity checker did not understand `until_day` (so correctly dated
claims scored as undated), and the conflict cases had to name the subject they
disagree about, since two claims cannot conflict until they are about the same
thing.

### Result: 100% on the hardened 43

| Metric | 7B | 7C.2 (31) | 7C.3 (43) |
|---|---|---|---|
| overall | 87.1% | 100% | **100%** |
| historical_reach | 0% | 100% | 100% |
| historical_validity_accuracy | n/a | 100% | 100% |
| temporal_abstention_accuracy | — | — | **100%** |
| conflict_reporting | — | — | **100%** |
| false_memory_rate | 0% | 0% | **0%** |
| current_state_contamination | 0% | 0% | **0%** |

`temporal_abstention_accuracy` scores both directions: saying "I cannot tell from
what I have" where a bound is too coarse, **and** giving a definite answer where
the record is sharp. Abstaining from everything would otherwise score perfectly
and be useless.

### Still saturated, and that still matters

The hardened suite is back at 100%. It is now a strong **regression gate** — it
caught two bugs that inspection did not — but it is once again a weak
**discriminator**, which is the property 7C.4 actually needs. A Graphiti
comparison run today would report a tie and prove nothing.

Before that comparison, it needs cases that this design is expected to *lose*:
three-hop chains where two edges are retired at different times, conflicting
accounts that a later stronger source resolves, entity aliases introduced after
the facts that use them, and intervals whose imprecision overlaps a neighbouring
claim. Whatever is added should embarrass both architectures on first contact,
or it is not yet hard enough.

The manifest keeps `baseline` (7B, never overwritten — it is the architectural
before/after) and `floor` (what the gate enforces, ratcheting upward), so a gain
cannot quietly decay back.
