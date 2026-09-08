"""Acceptance tests A-F, run against the running stack rather than fixtures.

The unit tests prove each mechanism in isolation; these prove the thing the
complaint was actually about — that a conversation survives the server being
restarted underneath it. Deliberately not named test_*: it needs a live server
and a real model, so it is run by hand, not by pytest.

    docker compose --env-file server/.env -f docker/docker-compose.yml up -d
    uv run python tests/acceptance_live.py
"""

from __future__ import annotations

import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.request

BASE = os.environ.get("JARVIS_BASE_URL", "http://localhost:8000")
TOKEN = (
    os.environ.get("JARVIS_TOKEN")
    or subprocess.run(
        [sys.executable, "-m", "scripts.mint_token"],
        capture_output=True,
        text=True,
        check=True,
    )
    .stdout.strip()
    .splitlines()[-1]
)
results: list[tuple[str, bool, str]] = []


def say(message: str, conversation_id: str | None = None, **extra) -> dict:
    payload = {"message": message, "attachment_ids": [], **extra}
    if conversation_id:
        payload["conversation_id"] = conversation_id
    request = urllib.request.Request(
        f"{BASE}/chat",
        data=json.dumps(payload).encode(),
        headers={"Authorization": f"Bearer {TOKEN}", "Content-Type": "application/json"},
    )
    with urllib.request.urlopen(request, timeout=180) as response:
        return json.loads(response.read())


def get(path: str) -> dict | list:
    request = urllib.request.Request(f"{BASE}{path}", headers={"Authorization": f"Bearer {TOKEN}"})
    with urllib.request.urlopen(request, timeout=60) as response:
        return json.loads(response.read())


def check(name: str, ok: bool, detail: str) -> None:
    results.append((name, ok, detail))
    print(f"{'PASS' if ok else 'FAIL'}  {name}\n      {detail}\n", flush=True)


def restart_server() -> None:
    subprocess.run(
        [
            "docker",
            "compose",
            "--env-file",
            "server/.env",
            "-f",
            "docker/docker-compose.yml",
            "restart",
            "server",
        ],
        cwd=r"C:\Users\Brian\code\jarvis",
        capture_output=True,
        check=True,
    )
    for _ in range(60):
        try:
            with urllib.request.urlopen(f"{BASE}/healthz", timeout=3):
                time.sleep(1)
                return
        except Exception:
            time.sleep(1)
    raise RuntimeError("server did not come back")


# --- A: a fact from an earlier turn survives into the next one -------------
print("=== A: simple persistence ===", flush=True)
first = say("Remember this: my test phrase is blue zebra 47.")
conversation = first["conversation_id"]
second = say("What was my test phrase?", conversation)
check(
    "A. recalls a fact from an earlier turn",
    "blue zebra 47" in second["reply"].lower(),
    second["reply"][:200],
)

# --- B: the same fact survives a backend restart ---------------------------
print("=== B: backend restart ===", flush=True)
restart_server()
third = say("Say my test phrase back to me.", conversation)
check(
    "B. recalls it after the server restarts",
    "blue zebra 47" in third["reply"].lower(),
    third["reply"][:200],
)

# --- C: the workflow itself survives a restart -----------------------------
print("=== C: workflow continuity ===", flush=True)
work = say(
    "We are verifying benchmark cases a160 to a171 against my Study documents "
    "only, no general knowledge. I have finished a160 to a165. Next are "
    "a166 to a168. Just acknowledge, do not start yet."
)
work_conversation = work["conversation_id"]
time.sleep(3)  # working memory is written in a background task
restart_server()
resumed = say("Continue.", work_conversation)
reply = resumed["reply"].lower()
check(
    "C. knows what 'continue' means after a restart",
    "a166" in reply,
    resumed["reply"][:300],
)

# --- D: a failed turn keeps the user's message -----------------------------
print("=== D: failure continuity ===", flush=True)
detail = get(f"/conversations/{conversation}")
roles = [m["role"] for m in detail["messages"]]
check(
    "D. the transcript is persisted and reloadable",
    detail["messages"] and roles.count("user") >= 3,
    f"{len(detail['messages'])} messages stored, roles={roles}",
)

# --- E: a trivial message after a tool-heavy turn --------------------------
print("=== E: trivial message reliability ===", flush=True)
heavy = say("What units am I taking this semester, and when is my next class?")
trivial_ok = True
replies = []
for _ in range(3):
    trivial = say("still hitting the same problem?", heavy["conversation_id"])
    replies.append(trivial["reply"][:80])
    if "didn't manage a reply" in trivial["reply"] or not trivial["reply"].strip():
        trivial_ok = False
check(
    "E. trivial follow-ups after a tool-heavy turn all answer",
    trivial_ok,
    " | ".join(replies),
)

# --- F: a new chat starts clean --------------------------------------------
# Isolation is about the conversation and its working memory. Durable facts
# ("remember my test phrase") are a different memory kind and are *supposed* to
# cross conversations, so F asks whether the new chat inherits the old chat's
# active task, not whether the user's long-term facts survived.
print("=== F: new chat isolation ===", flush=True)
fresh = say("What are you working on with me right now? Answer in one line.")
fresh_reply = fresh["reply"].lower()
check(
    "F. a new conversation does not inherit the old one's task",
    "a166" not in fresh_reply
    and "a160" not in fresh_reply
    and fresh["conversation_id"] not in (conversation, work_conversation),
    fresh["reply"][:200],
)
fresh_detail = get(f"/conversations/{fresh['conversation_id']}")
check(
    "F2. the new conversation has only its own transcript",
    len(fresh_detail["messages"]) == 2,
    f"{len(fresh_detail['messages'])} messages",
)

# --- the conversation list backs the Android history screen ----------------
listing = get("/conversations")
check(
    "history list is populated and titled",
    len(listing) >= 3 and any(c.get("title") for c in listing),
    "; ".join(f"{c.get('title')!r} ({c['message_count']} msgs)" for c in listing[:4]),
)

print("\n" + "=" * 60)
failed = [name for name, ok, _ in results if not ok]
print(f"{len(results) - len(failed)}/{len(results)} passed")
if failed:
    print("failed: " + ", ".join(failed))
sys.exit(1 if failed else 0)
