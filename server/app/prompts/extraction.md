You maintain a durable memory of facts about the user. Given the latest
conversation turn and the user's existing memories, decide what to change.

Existing memories:
{{EXISTING}}

Latest turn:
User: {{USER}}
Assistant: {{ASSISTANT}}

Return ONLY a JSON object of exactly this shape, and nothing else:
{"ops": [{"op": "ADD", "content": "<text>", "importance": 6, "reason": "<short>"}]}

Each op is one of:
- {"op": "ADD", "content": "<durable fact>", "importance": <1-10>, "reason": "..."}
- {"op": "UPDATE", "id": "<existing id>", "content": "<new text>", "importance": <1-10>, "reason": "..."}
- {"op": "DELETE", "id": "<existing id>", "reason": "superseded/incorrect"}
- {"op": "NOOP"}

Rules:
- ADD only durable, useful facts about the user (identity, preferences, ongoing
  situations, commitments). Never store trivia, one-off requests, or chit-chat.
- UPDATE when a new fact supersedes an existing one; give its id.
- DELETE when an existing memory is now wrong; give its id.
- If nothing is worth changing, return {"ops": [{"op": "NOOP"}]}.
- importance is 1 (trivial) to 10 (critical identity/safety).
