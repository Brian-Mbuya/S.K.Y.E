"""Run the API with hot reload on the port the environment assigns.

    PORT=8001 uv run python -m scripts.dev_server

uvicorn's CLI takes a port flag and nothing else; the desktop preview hands
the port over as PORT so two sessions never fight over one number. The
deployment is the compose container — this is the dev loop only.
"""

from __future__ import annotations

import os

import uvicorn

if __name__ == "__main__":
    uvicorn.run(
        "app.main:app",
        host=os.environ.get("HOST", "0.0.0.0"),
        port=int(os.environ.get("PORT", "8001")),
        reload=True,
    )
