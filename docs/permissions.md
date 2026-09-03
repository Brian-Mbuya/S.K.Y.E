# Permissions & trust model

> Stub for M0. Fleshed out in M2 (policy engine) and M8 (home agent).

## Tiers

| Tier | Meaning | Behaviour |
|---|---|---|
| `READ` | Query only, no side effects | Auto-execute |
| `WRITE` | Reversible mutation (note, task, reminder) | Auto-execute + audit row |
| `SENSITIVE` | Irreversible, external, or destructive | Create `pending_action`, require explicit user approval |
| `RESTRICTED` | Off by default | Refuse unless unlocked in config |

## Rule of Two

Every turn carries a `trust_context`. If any content in the turn came from an
untrusted source (web fetch, incoming notification, file contents, email), the
maximum permitted tier for that turn drops to `READ`. Enforced in Python, in the
executor, before dispatch. The model gets no vote.

## Enforcement invariant

Policy is enforced **outside** the model. `permissions/` must not import from
`brain/`. Every dispatch writes exactly one `tool_executions` audit row.
