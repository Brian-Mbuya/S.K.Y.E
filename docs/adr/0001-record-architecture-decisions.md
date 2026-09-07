# 0001. Record architecture decisions

Date: 2026-09-07
Status: accepted

## Context

Decisions in this project were previously recorded as prose in `CLAUDE.md` under
"Decisions log". That worked while there were ten of them. It does not scale, it
has no per-decision status, and it gives a superseded decision the same weight as
a current one — so old choices get relitigated in new sessions.

`ROADMAP.md` §6 requires ADRs for the non-obvious decisions.

## Decision

Every non-obvious decision gets `docs/adr/NNNN-slug.md` with this shape:

```
# NNNN. <decision>
Date: YYYY-MM-DD
Status: accepted | superseded by NNNN
## Context
## Decision
## Consequences
## Evidence   (numbers, benchmarks, or the constraint that forced it)
```

An ADR is never edited to change its meaning. It is superseded by a new one.

The `CLAUDE.md` decisions log stays as the short index of working agreements;
anything with real consequences moves to an ADR and is referenced from there.

Mandatory ADRs per the roadmap: datastore, embedding model + dimension, chunking
strategy, planner weights, exact-alarm policy, FSRS implementation + version.

## Consequences

- A decision has one home and one status.
- "Why is it like this?" is answerable without reading git history.
- Slight overhead per decision. Acceptable; the alternative is re-deciding.

## Evidence

Phase 0's audit found three documents (`CLAUDE.md`, `README.md`,
`docs/architecture.md`) all independently explaining that Supabase and Render
were dropped, and a spec-level fork (§3.4 of the roadmap) proposing to decide
something the code had already settled months earlier.
