# Jarvis — Architecture

Single-user personal assistant, self-hosted. The LLM reasons; deterministic
software owns storage, retrieval, scheduling, notifications, and permissions.
This document records the *infrastructure* decisions. See
[`permissions.md`](permissions.md) for the trust/policy model and
[`../CLAUDE.md`](../CLAUDE.md) for the working agreement.

## Hosting & deployment

**Primary host: a Dell OptiPlex on the home LAN.** Not a cloud provider.

- Everything runs in **Docker Compose** on the Dell: FastAPI, the background
  worker, PostgreSQL (pgvector image), and — later — Ollama. `docker-compose.yml`
  is the real deployment, not a dev-only convenience.
- **Remote access is Tailscale.** The Dell and the phone join one tailnet and
  address each other over it. We **assume CGNAT** (Kenyan mobile data / home
  ISP), so there is deliberately **no port-forwarding, no DDNS, no public
  ingress**. Nothing about Jarvis is exposed to the public internet.
- **Android base URL is runtime-configurable** (an app setting), not a compile
  constant. In development it points at the Dell's LAN IP; over Tailscale it
  points at the Dell's tailnet address. Same binary, different setting.
- **Render and Supabase are not used.** Any `render.yaml` or Supabase config is
  legacy and should be removed.

## Auth

**Self-issued, single-user JWT.** There is exactly one user.

- Tokens are signed with `JARVIS_JWT_SECRET` (from env), **HS256, via PyJWT**,
  with a long expiry, carrying one hardcoded `JARVIS_USER_ID` from config.
- **PyJWT, not python-jose.** python-jose is effectively unmaintained (last
  release 2021) and carries algorithm-confusion CVEs; PyJWT is actively
  maintained and already a dependency. Zero new packages.
- The FastAPI dependency shape — `get_current_user_id()` — is **unchanged** from
  the M0 Supabase version, so the mechanism stays swappable (e.g. back to an
  IdP later) without touching call sites.
- **Every table still carries `user_id`.** Single-user today; the column keeps
  multi-tenant/row-scoping cheap if that ever changes.
- A small **token-mint utility** (script or Make target) issues the phone's
  long-lived token from `JARVIS_JWT_SECRET` + `JARVIS_USER_ID`. This replaces
  Supabase's token issuance and is new work.

Token verification failures reject with 401. Because the secret is symmetric, it
both signs and verifies — keep it out of the repo and off the phone in plaintext
(the phone holds only the *issued token*, never the secret).

## Data & backups

Postgres is local and now **our responsibility to back up.**

- **Nightly `pg_dump -Fc`** (custom format — compact, supports selective
  restore) to a local backup directory on the Dell.
- **Retention:** 7 daily + 4 weekly, pruned by age.
- **Restore is one command**, documented in the README.
- The restore is **tested at least once**, into a *throwaway scratch database* —
  never against the live DB.

Run the dump as a Compose service (or host cron/systemd-timer) that connects to
the `db` container. The backup directory should itself be copied off the Dell
periodically (an external disk or a second machine) — a backup that only lives
on the machine it protects is not a backup.

## Reliability — the always-on tradeoff

Moving from an always-on cloud to a single Dell has one real cost: **when the
Dell is down, Jarvis is down.** Power cuts and ISP outages are routine, and this
directly threatens the highest-value feature — reminders firing on time — and
campus access (Tailscale still needs the Dell up *and* online).

Design consequences (see CLAUDE.md non-negotiable #7):

- **Reminders must not depend on the server being up.** As of ADR 0005 the
  **device is the mechanism**: the server expands recurrence into concrete
  reminder instants, the phone stores them in Room, and `AlarmManager` fires
  them. The server stays authoritative for reminder *content* and reconciles
  missed fires within a bounded window on boot.
- **FCM is a supplement, not the path.** It needs the host to have outbound
  internet (host → Google); Tailscale does not help there, and a home-internet
  outage would mean no push at all. Nothing may depend on it.
- **Cheap mitigations:** a small UPS on the Dell + router covers short grid cuts;
  a throwaway always-on VPS as an FCM relay is a later option if outages prove
  painful (the original V2 plan paired "move to the Dell" with "a cheap VPS" for
  exactly this reason).

## Trust boundary — message ingestion (forward-looking)

Scheduled *after* M4c (confirmation flow), not before. When Jarvis reads incoming
phone messages (SMS / WhatsApp / M-Pesa via Android
`NotificationListenerService`), attacker-controlled text enters the reasoning
loop — the exact scenario the Rule-of-Two clamp exists for. Design intent:

- Every captured message is `trust_context = UNTRUSTED`, **permanently**; any
  turn whose context includes one is clamped to READ by the policy engine.
- Untrusted text is never concatenated into the system prompt; it goes in a
  clearly delimited, labelled user-role block.
- No auto-replies and no auto-actions triggered by message content, ever.

**Known gaps this design does _not_ close** (record them; do not pretend they are
solved):

1. The clamp stops *tools*, not *persuasion* — a summary of an injected message
   can still socially-engineer the human. Summaries must show provenance and
   never present message content as authoritative instruction.
2. Non-redacted untrusted bodies are still sent to the cloud LLM for
   summary/extraction — an exfiltration channel for anyone who can text you.
3. The listener can capture OTP/2FA codes from allowlisted apps; redaction must
   cover code-shaped content.
4. The notification `sender` field is attacker-controllable — never trust it for
   any consequential decision.
5. Notifications are truncated/coalesced and the listener is silently killed on
   Transsion/Tecno devices — captured data is partial and lossy; "nothing
   captured" is not proof nothing happened.
6. Retrieval re-injects untrusted rows into later turns — those turns must be
   clamped too (key the clamp on content present in context, not on the trigger).
7. Approving an extracted `pending_action` promotes untrusted-origin content into
   memory; such memories need a persistent provenance flag, or the "no promotion
   path" guarantee has a hole.
