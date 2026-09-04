"""v3 rule: no model-string literal may appear in app/ code. Models live in the
`models` config table (seed only in the migration + test fixtures).
"""

import re
from pathlib import Path

_APP = Path(__file__).resolve().parents[1] / "app"
_PATTERN = re.compile(r"(gemini-|gpt-|claude-|ollama/)")


def test_no_model_string_literals_in_app_code() -> None:
    offenders: list[str] = []
    for path in _APP.rglob("*.py"):
        for lineno, line in enumerate(path.read_text(encoding="utf-8").splitlines(), start=1):
            if _PATTERN.search(line):
                offenders.append(f"{path.relative_to(_APP.parent)}:{lineno}: {line.strip()}")
    assert not offenders, "Model strings must live in the models table, not code:\n" + "\n".join(
        offenders
    )
