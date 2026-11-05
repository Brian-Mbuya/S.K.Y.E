# The P4 judging plots: results

Run `judge_eval.py` only while Brian isn't using Skye: it shares the card with `/jarvis/talk`.

## 2026-11-04, the serving 4B instruct model, titles the prompt was not tuned on

Stopped after 16 of 20 titles, because it was making his chat time out (60 s) on the same card. The four not run are
Ted Lasso, Death Note, Breaking Bad and Fleabag. This run predates the 40 s cut-off and the keep-away in `judge.tick`.

| | |
|---|---|
| First trait is one I expected | 14 of 14 finished |
| Any trait is one I expected | 14 of 14 finished |
| "comfort" on a story that should never have it | 0 of 4 heavy titles finished (Whiplash, Gone Girl, Parasite, Manchester by the Sea) |
| Spoiler in a pitch, read by a person | none in 14 |
| Timed out at 90 s while chat was on the card | 2 (Oldboy, Knives Out) |
| Time per title | 3 to 4 s with the card to itself, up to 85 s sharing it |

The expected sets are generous and mine, written before the run, so "14 of 14" means no obvious mistake, not perfect
judgement. What it still gets wrong:

- La La Land came back light and "comfort", missing its bittersweet end.
- 500 Days of Summer came back "comfort", missing that it hurts.
- Your Name missed its twist.
- Pitches are samey: "heartfelt" a lot.

Before the prompt changed (15 tuning titles, every trait graded 0 to 3): 26 of 29 expected traits, but nearly everything
"comfort" (Life Is Beautiful 3 of 3) and Memento spoiled in its pitch.

## 2026-11-05, plain JSON mode (the serving 4B instruct, the same 20 titles, the whole set this time)

Given a JSON schema the model wrote blank space until cut off, so the run above was mostly that failure, and its "up to 85 s" was not
only the shared card.

| | |
|---|---|
| First trait is one I expected | 20 of 20 |
| Any trait is one I expected | 20 of 20 |
| "comfort" on a story that should never have it | 0 |
| Timed out | 0 |
| Time per title | 3 to 8 s, mean 6 s |

Still wrong: Your Name missed its twist, La La Land came back uplifting with no devastating, and "mastery" is overused (Oldboy,
Parasite). Gone Girl's pitch says it has "a brilliant twist". The key is generous and mine, so read this as no obvious mistake.
