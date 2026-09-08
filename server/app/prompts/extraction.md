You maintain a durable memory of facts about the user. Given the latest
conversation turn and the user's existing memories, decide what to change.

Existing memories:
{{EXISTING}}

Latest turn:
User: {{USER}}
Assistant: {{ASSISTANT}}

Return ONLY a JSON object of exactly this shape, and nothing else:
{"ops": [{"op": "ADD", "content": "<text>", "kind": "fact", "importance": 6, "reason": "<short>"}]}

"kind" says whether the statement outlives this conversation:
- "fact" — true next month regardless of what we are doing now. "Brian is in
  his final year at Chuka University." "Brian prefers morning study sessions."
  "Brian is taking COSC 434 this semester."
- "task" — what we happen to be doing right now, or a step in it. "Brian is
  currently verifying cases a166-a168." "He is waiting for the build."
  "He paused after a165." Mark these "task"; they will be discarded here,
  because the conversation already remembers them.
When in doubt between the two, ask whether a *different* conversation next week
should open by being told this. If not, it is a task.

Each op is one of:
- {"op": "ADD", "content": "<durable fact>", "importance": <1-10>, "reason": "..."}
- {"op": "UPDATE", "id": "<existing id>", "content": "<new text>", "importance": <1-10>, "reason": "..."}
- {"op": "DELETE", "id": "<existing id>", "reason": "superseded/incorrect"}
- {"op": "NOOP"}

Rules:
- ADD only durable, useful facts about the user (identity, preferences, ongoing
  situations, commitments). Never store trivia, one-off requests, or chit-chat.
- Do NOT store what the user is doing *right now*. "Brian is currently verifying
  cases a166-a168", "he is waiting for the build", "he asked me to check the
  timetable" — these belong to the conversation's working memory, not here, and
  storing them permanently means recall later returns a stale task instead of a
  fact. Store the lasting version if there is one ("Brian maintains a RAG
  benchmark for Jarvis") and nothing otherwise.
- If the turn restates something already listed above, UPDATE that memory by id.
  Never ADD a second version of a fact that is already stored.
- UPDATE when a new fact supersedes an existing one; give its id.
- DELETE when an existing memory is now wrong; give its id.
- If nothing is worth changing, return {"ops": [{"op": "NOOP"}]}.
- importance is 1 (trivial) to 10 (critical identity/safety).
