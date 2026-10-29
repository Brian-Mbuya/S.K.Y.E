# Skye — 2026-10-29 evening: interests, faster location, follow-ups, formatted answers

Written for ChatGPT's review. Follows `2026-10-29-before-home.md`. Brian: "add a way to show what am most interested in so
it can keep me informed about that but don't remove stuff am less interested in just don't mention it after I stop
reacting to it, location takes too long to update … ask … if you are there for like an hour or more … make sure the phone
model understands these real world stuff … let her research it till it makes sense … let the input bar understand follow
up questions, and … format it output properly".

## What changed

1. **Formatted answers** (`capture/CaptureBar.formatted`): "- " / "• " / "* " lines become bullets, `**bold**` is bold,
   and a single long paragraph is broken at its sentences. Nothing else is read as markup.
2. **Follow-ups on the phone** (`ai/PhoneMind.gemma`). With the Dell (the P4, which already took the last three turns),
   follow-ups already worked. With the Dell away, the phone gave a one-shot answer in code. Now Gemma gets his line, the
   last three turns, the day's briefing, and what the phone found (its own answer in code, which includes the web
   look-up for a plain fact). It answers in a few sentences, formatted for the screen. Every number it says must appear in
   those, else the phone's own answer stands. 30 s limit, the model load included.
3. **"Research till it makes sense", honestly**: Gemma E2B on the phone cannot browse by itself; the phone looks things
   up for it (the web for a plain fact, the map for a place) and passes the result in. It is told to say it is not sure
   rather than make up a time, number, place or name, and the number check backs that in code. It does not loop over
   searches: on the phone's CPU each extra pass costs seconds.
4. **Location**: the worker asks for a fresh fix when the last is over 8 minutes old (was 20). A place still needs 5
   minutes held to count (it stops "walked past the gym" from being a visit). New: an hour or more somewhere none of
   his places is, with a sharp fix, outside the night, HOME asks once: "Are you at <the map's name>?" with "Yes, save
   it" (saved under the map's kind, known next time) or "Not now" (asked again in 3 h). The place's name was already
   read from the phone's map (geocoder) since 09-29.
5. **Interests** (`ai/Interests`): each news topic keeps how often it was shown and when he opened it. Its score is
   mentions in his chats plus his reactions, which decay (half-life 14 days). Shown 5 times without an open, it goes
   QUIET: kept and listed, left out of the brief, and back as soon as he opens it. The morning brief orders its topics
   by this. Opening the news on HOME counts as reacting to its topics. The news sheet lists "Following" and "Quiet".

## Checked

- 990 JVM tests, 0 failures (new `FormattedTest`). Not driven on the phone yet: it goes out in the next staged build.
