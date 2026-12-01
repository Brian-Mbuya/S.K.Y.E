# 2026-12-02 — Repo housekeeping for the public beta

From an outside review Brian pasted: the repo had no description, no topics and no licence, and an old "Jarvis Android
0.2.112" release beside "Skye 0.2 beta".

- `LICENSE`: MIT, copyright Brian Mbuya; the bundled fonts keep their OFL. README gains a License section.
- GitHub description and topics set (repo settings, not in this diff).
- The `android-latest` release is the CI's over-the-air channel (`android-ota.yml` creates and edits it), so it is
  kept and renamed "Skye nightly … (automatic build)", in the workflow too, so the next run does not name it Jarvis.
