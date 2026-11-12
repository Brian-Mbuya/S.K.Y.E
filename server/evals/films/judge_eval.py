"""Live, opt-in: the P4 on titles it was never tuned on, through the same prompt and instructor path
the judge uses.

    FILMS_MODEL=ollama_chat/<serving 4B> OLLAMA_BASE_URL=http://host.docker.internal:11434 \
        uv run --no-sync python -m evals.films.judge_eval

Scores: the first trait is one we expected; at least one trait is; "comfort" on a story that should
never have it;
a pitch holding a word of the plot's ending is printed for a person to read, not scored.
"""

from __future__ import annotations

import asyncio
import os
import time

from app.brain.model_config import ModelSpec
from app.brain.provider import BrainProvider
from app.films import judge

# (title, year, kind, what defines it, heavy: never comfort). Chosen before any run; none is in the
# 15 the prompt was tuned on.
HELD_OUT = [
    ("Amélie", 2001, "movie", {"romance", "comfort", "funny", "wit_charm"}, False),
    ("Silver Linings Playbook", 2012, "movie", {"romance", "funny", "uplifting"}, False),
    ("500 Days of Summer", 2009, "movie", {"romance", "devastating", "funny"}, False),
    ("The Notebook", 2004, "movie", {"romance", "devastating"}, False),
    ("La La Land", 2016, "movie", {"romance", "mastery", "devastating"}, False),
    ("Whiplash", 2014, "movie", {"mastery"}, True),
    ("Gone Girl", 2014, "movie", {"twist", "mind_game", "villain_wins"}, True),
    ("Parasite", 2019, "movie", {"twist", "villain_wins", "mind_game", "devastating"}, True),
    ("Oldboy", 2003, "movie", {"twist", "devastating", "villain_wins"}, True),
    ("Knives Out", 2019, "movie", {"mind_game", "twist", "wit_charm"}, False),
    ("Manchester by the Sea", 2016, "movie", {"devastating"}, True),
    ("The Intouchables", 2011, "movie", {"friendship", "funny", "uplifting"}, False),
    ("Coco", 2017, "movie", {"uplifting", "friendship", "devastating", "meaning"}, False),
    ("Soul", 2020, "movie", {"meaning", "uplifting", "mastery"}, False),
    ("Your Name", 2016, "movie", {"romance", "twist"}, False),
    ("Sherlock", 2010, "series", {"wit_charm", "mind_game", "twist"}, False),
    ("Breaking Bad", 2008, "series", {"villain_wins", "mastery", "devastating", "mind_game"}, True),
    ("Ted Lasso", 2020, "series", {"funny", "uplifting", "comfort", "friendship"}, False),
    ("Death Note", 2006, "series", {"mind_game", "villain_wins", "twist"}, True),
    ("Fleabag", 2016, "series", {"funny", "devastating", "wit_charm", "romance"}, False),
]


async def main() -> None:
    spec = ModelSpec(
        os.environ["FILMS_MODEL"],
        {
            "api_base": os.environ["OLLAMA_BASE_URL"],
            "think": False,
            "timeout": 300,
            "instructor_mode": judge.MODE,
            "max_tokens": judge.MAX_TOKENS,
        },
    )
    brain = BrainProvider(models={"default": spec, judge.ROLE: spec})

    async def ask(messages: list[dict], model: type) -> object:
        out, _usage, _cost = await asyncio.wait_for(
            brain.reason_structured(messages, response_model=model, role=judge.ROLE), judge.CALL_S
        )
        return out

    first = some = leak = missing = hung = 0
    secs: list[float] = []
    for title, year, kind, want, heavy in HELD_OUT:
        text = await judge.fetch(title, year, kind)
        if text is None:
            missing += 1
            print(f"NO TEXT  {title} ({year})")
            continue
        who = f"{title} ({year})"
        at = time.time()
        try:
            out = await ask(
                [
                    {"role": "system", "content": judge.SYSTEM},
                    {
                        "role": "user",
                        "content": (
                            f"{who}\n\n{text.intro}\n\nPlot: {judge.plot_for_model(text.plot)}"
                        ),
                    },
                ],
                judge.Traits,
            )
            pitch = await ask(
                [
                    {"role": "system", "content": judge.PITCH},
                    {"role": "user", "content": f"{who}\n\n{text.intro}"},
                ],
                judge.Pitch,
            )
        except TimeoutError:
            hung += 1
            print(f"HUNG     {who}", flush=True)
            continue
        secs.append(time.time() - at)
        traits = list(out.traits)
        first += bool(traits) and traits[0] in want
        some += bool(set(traits) & want)
        leak += heavy and "comfort" in traits
        print(
            f"{who} | {secs[-1]:.0f}s | {traits} {out.tone} | wanted {sorted(want)} | "
            f"{text.source}\n   {pitch.pitch}",
            flush=True,
        )
    n = len(HELD_OUT) - missing - hung
    print(
        f"\nfirst trait right {first}/{n}; some trait right {some}/{n}; "
        f"comfort on a heavy story {leak}; no text {missing}; hung {hung}; "
        f"mean {sum(secs) / max(1, len(secs)):.0f}s"
    )


if __name__ == "__main__":
    asyncio.run(main())
