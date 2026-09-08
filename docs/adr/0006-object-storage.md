# 0006. MinIO for uploaded originals

Date: 2026-09-08
Status: accepted

## Context

Ingestion extracted text from an upload and discarded the bytes. That made two
things impossible: checking a transcription against the page it came from, and
re-running OCR after fixing a bug without asking the user to upload again.

The spec is explicit that the original is evidence and is retained forever
(§5), because handwriting OCR is probabilistic. ADR 0002 deliberately left
object storage undecided until there was something to store; there now is.

Options considered:

- **A bind-mounted directory served by FastAPI.** Simplest, no new service.
  But every byte of every upload streams through the API process both ways, and
  there is no signed-URL path — the roadmap's Phase 4 requirement that large
  PDFs not stream through FastAPI would be unmet from the start.
- **MinIO in Compose.** One service, S3-compatible, real presigned URLs, and
  the same client code works unchanged if this ever moves to a managed bucket.
- **A managed bucket.** Rejected for the same reasons as ADR 0002: an external
  dependency and an internet requirement for local development, for one user on
  a private tailnet.

## Decision

**MinIO as a Compose service**, addressed through boto3 in
`app/storage.py`.

- Keys are `<user_uuid>/<document_uuid>/original.<ext>`. Never a filename: the
  user's filenames contain a registration number.
- An upload that cannot be stored is **refused**, not accepted. Accepting a
  document whose original is already lost produces exactly the untrustworthy
  transcription this ADR exists to prevent.
- The object is deleted last during a document delete, after the database
  transaction commits. An orphaned object is recoverable; a deleted one is not.
- boto3 is synchronous, so calls are pushed to a thread. For one student's
  uploads that is more than adequate and avoids another async dependency.

## Consequences

- One more container, one more volume (`jarvis_objects`) to include in any
  off-host backup. `docs/runbook.md` covers the database; the object volume is
  currently **not** in the nightly dump — noted as a gap to close.
- Presigned URLs are generated against the internal endpoint
  (`http://storage:9000`), so they are usable from the server and the tailnet
  but not from outside it. That matches the deployment.

## Evidence

Six documents had already been ingested with their originals discarded; their
`storage_key` is null and `/documents/{id}/source` reports that honestly rather
than pretending. Verified after the change: a two-page upload stored
`brian/<doc>/original.pdf`, and deleting the document removed both the rows and
the object.
