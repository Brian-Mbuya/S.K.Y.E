# Jarvis UI Brief

## 1. Product purpose

Jarvis is a private personal assistant for one owner. The current M0 surface has
one job: communicate whether the private workspace is ready without promising
features that do not exist yet.

## 2. Audience

The sole owner, using desktop or mobile, who wants a calm and trustworthy entry
point rather than an engineering console.

## 3. Visual direction

Dark graphite canvas, restrained cyan illumination, generous negative space,
precise typography, and one orbital core as the signature visual. The mood is
quiet, capable, private, and futuristic without becoming theatrical.

## 4. Interaction principles

- Show only actions backed by working product behavior.
- Prefer one clear state over grids of speculative widgets.
- Keep motion slow and ambient, with reduced-motion support.
- Keep touch targets and responsive layouts comfortable on small screens.

## 5. Current surface

The home page shows brand presence, a short welcome, and workspace availability.
It checks readiness automatically and offers a retry action only when unavailable.

## 6. Learned constraints

- **2026-09-03** — Keep infrastructure configuration, endpoints, credentials, API
  details, and test/debug tooling entirely out of the product interface. *Why:*
  those concerns belong to the backend and deployment layer; exposing them adds
  noise and risks leaking sensitive implementation details.
- **2026-09-04** — Paper ingestion starts with uploaded PDFs and uploaded images;
  do not add in-app camera capture yet. *Why:* most source papers are already
  online, and third-party camera views produce worse images than the phone's own
  AI-enhanced camera app. Let the user capture externally and upload the result.
