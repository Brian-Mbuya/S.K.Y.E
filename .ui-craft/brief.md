# Jarvis UI Brief

## 1. Product purpose

Jarvis is a private personal assistant for one owner. The current M0 surface has
one job: communicate whether the private workspace is ready without promising
features that do not exist yet.

## 2. Audience

The sole owner, using desktop or mobile, who wants a calm and trustworthy entry
point rather than an engineering console.

## 3. Visual direction

Warm graphite canvas, a single coral-orange accent (`#FF7A4D`), generous
negative space, precise typography, and one arc core as the signature visual.
The mood is quiet, capable, private, and futuristic without becoming theatrical.

Orange is the only saturated colour in the app, which is what makes it readable
as signal: a highlight that is everywhere highlights nothing. Glow is reserved
for state that is live *now* — a running block, a countdown — and nothing else.
The canvas is warm graphite rather than black; coral on true black reads as
cheap and hairline borders vanish against it.

Dark only. A light variant is a second design to maintain, and neither of the
two moments this app is used in — a desk at night, a lecture hall — wants one.

Tokens live in `.ui-craft/prototype/tokens.css` and are transcribed into
`ui/theme/Theme.kt`. The browser prototype beside it is the reference: Compose
cannot be previewed in the agent environment, so the design is agreed there
first and ported afterwards.

## 4. Interaction principles

- Show only actions backed by working product behavior.
- Prefer one clear state over grids of speculative widgets.
- Keep motion slow and ambient, with reduced-motion support.
- Keep touch targets and responsive layouts comfortable on small screens.

## 5. Current surface

Three tabs: **Today**, **Jarvis**, **Study**. Six was too many for one person's
app and left every label truncated; Tasks moved onto Today where they are
actually read, and Library and Setup hang off Study's app bar because they are
where you go having already decided what you want.

Today answers one question — what am I meant to be doing right now — with the
day drawn as an arc from wake to sleep and the current block inside it. Every
block carries the planner's own reason for being there.

## 6. Learned constraints

- **2026-09-03** — Keep infrastructure configuration, endpoints, credentials, API
  details, and test/debug tooling entirely out of the product interface. *Why:*
  those concerns belong to the backend and deployment layer; exposing them adds
  noise and risks leaking sensitive implementation details.
- **2026-09-04** — Paper ingestion starts with uploaded PDFs and uploaded images;
  do not add in-app camera capture yet. *Why:* most source papers are already
  online, and third-party camera views produce worse images than the phone's own
  AI-enhanced camera app. Let the user capture externally and upload the result.
- **2026-09-09** — Navigation icons are drawn in `ui/JarvisIcons.kt`, not
  imported. *Why:* emoji ignore tint, render in whatever the system font
  decides, and sit at the wrong optical weight beside 1.8px strokes;
  `material-icons-extended` is ~10MB for nine glyphs, and the subset shipped
  with material3 is not something to guess at when the build cannot be run
  locally.
- **2026-09-09** — The planner's `reasons` are rendered verbatim, joined with
  "·". *Why:* they are the server's arithmetic and the whole point of Phase 7.
  Neither the app nor the model may reorder the plan or substitute a more
  persuasive rationale — the same rule the system prompt puts on Jarvis.
- **2026-09-09** — A skipped block produces no notification, no colour change
  beyond dimming, and no second sentence. *Why:* the planner already responds by
  raising that topic's priority tomorrow. That is the entire response it gets.
