"""Ingest a folder of documents the way an upload would, in one go.

    uv run python -m scripts.ingest_folder "B:/past papers/cosc 434"          # dry run
    uv run python -m scripts.ingest_folder "B:/past papers/cosc 434" --apply
    uv run python -m scripts.ingest_folder ~/Documents/docs --apply --classify

Sixty-five papers one at a time through the phone is not a workflow; this is
the same pipeline the upload endpoint runs — original kept in storage, pages
read, chunks indexed, a past paper read for its questions — without the HTTP
hop. Each file is linked to the unit its name starts with ("COSC 434 (2).pdf"
→ COSC 434) when that unit exists; anything else is left unlinked and said so.
Duplicates by content hash are skipped, as an upload would be.

Classification (the model's guess at the document type) is off unless asked:
on a CPU it is minutes per document and the type is already given here.
"""

from __future__ import annotations

import argparse
import asyncio
import mimetypes
import re
from pathlib import Path

from app.academics.setup_service import AcademicError, resolve_course
from app.brain.model_config import build_brain
from app.config import get_settings
from app.db import SessionLocal
from app.ingest.classify import classify_document
from app.ingest.pipeline import find_duplicate, process_document, sha256_hex
from app.ingest.questions import is_paper, read_past_paper
from app.memory.embeddings import get_embedder
from app.models import Document
from app.retrieval.corpus import index_document
from app.storage import get_store, object_key

_UNIT = re.compile(r"^\s*([A-Za-z]{4})\s*-?\s*(\d{3})")
_SKIP = {".docx", ".doc", ".pptx", ".txt"}  # not readable by the pipeline yet


def unit_of(filename: str) -> str | None:
    match = _UNIT.match(filename)
    return f"{match.group(1).upper()} {match.group(2)}" if match else None


async def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--doc-type", default="past_paper")
    parser.add_argument("--apply", action="store_true", help="actually ingest")
    parser.add_argument("--classify", action="store_true", help="also run the model classifier")
    parser.add_argument("--user", default=None)
    args = parser.parse_args()

    settings = get_settings()
    user_id = args.user or settings.jarvis_user_id
    files = sorted(
        p for p in args.folder.iterdir() if p.is_file() and p.suffix.lower() not in _SKIP
    )
    if not files:
        print("nothing to ingest")
        return 1

    ingested = skipped = 0
    async with SessionLocal() as session:
        embedder = get_embedder(settings)
        brain = await build_brain(session, settings)
        store = get_store(settings)
        if args.apply:
            await store.ensure_bucket()
        for path in files:
            data = path.read_bytes()
            existing = await find_duplicate(session, user_id=user_id, sha256=sha256_hex(data))
            unit = unit_of(path.name)
            course_id = None
            if unit:
                try:
                    course_id = (await resolve_course(session, user_id, unit)).id
                except AcademicError:
                    course_id = None
            label = f"{path.name:40} {unit or '-':10} {'linked' if course_id else 'no unit'}"
            if existing is not None:
                print(f"skip  {label}  (already ingested as {existing.filename})")
                skipped += 1
                continue
            if not args.apply:
                print(f"would {label}")
                continue

            content_type = mimetypes.guess_type(path.name)[0]
            doc = Document(
                user_id=user_id,
                course_id=course_id,
                doc_type=args.doc_type,
                filename=path.name,
                content_type=content_type,
                sha256=sha256_hex(data),
                size_bytes=len(data),
                ocr_status="pending",
            )
            session.add(doc)
            await session.flush()
            key = object_key(user_id, doc.id, content_type=content_type, filename=doc.filename)
            await store.put(key, data, content_type=content_type)
            doc.storage_key = key
            await session.commit()

            await process_document(session, doc, data, brain=brain, settings=settings)
            if doc.ocr_status != "done":
                print(f"FAIL  {label}  ({doc.ocr_status}: {doc.error})")
                continue
            if args.classify:
                await classify_document(session, doc, brain=brain)
                await session.commit()
            chunks = await index_document(session, doc, embedder=embedder)
            await session.commit()
            summary = ""
            if is_paper(doc):
                reading = await read_past_paper(session, doc, brain=brain)
                summary = f", {reading.summary()}" if reading else ", not read"
            print(f"done  {label}  ({chunks} chunks{summary})")
            ingested += 1

    print(f"\n{ingested} ingested, {skipped} skipped")
    if not args.apply:
        print("dry run; pass --apply to ingest")
    return 0


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main()))
