"""Object storage for uploaded originals.

The original file is evidence. OCR is probabilistic — especially on
handwriting — so a transcription is only trustworthy if the page it came from
can still be looked at. Text extraction without the source is a machine for
studying the wrong formula.

S3-compatible, backed by MinIO in Compose. Keys are
``<user_uuid>/<document_uuid>/original.<ext>``: never a filename, because
filenames carry registration numbers.

boto3 is synchronous, so every call is pushed to a thread. For one student's
uploads that is entirely adequate, and it avoids another async dependency.
"""

from __future__ import annotations

import asyncio
import logging
import mimetypes
from dataclasses import dataclass
from functools import lru_cache
from typing import Any

import boto3
from botocore.client import Config
from botocore.exceptions import BotoCoreError, ClientError

from app.config import Settings

logger = logging.getLogger(__name__)

# Extension by content type, used only to build a tidy object key.
_EXTENSION = {
    "application/pdf": "pdf",
    "image/png": "png",
    "image/jpeg": "jpg",
    "image/tiff": "tif",
    "image/webp": "webp",
}


class StorageError(RuntimeError):
    """Storage is unreachable or refused the operation."""


@dataclass(frozen=True)
class StoredObject:
    key: str
    size_bytes: int


def object_key(user_id: str, document_id: str, *, content_type: str | None, filename: str) -> str:
    extension = _EXTENSION.get((content_type or "").lower())
    if extension is None:
        guessed = mimetypes.guess_extension(content_type or "") or ""
        extension = guessed.lstrip(".") or (
            filename.rsplit(".", 1)[-1].lower() if "." in filename else "bin"
        )
    # Only the ids appear in the path. The user's filename never does.
    return f"{user_id}/{document_id}/original.{extension}"


class ObjectStore:
    def __init__(self, settings: Settings) -> None:
        self._bucket = settings.storage_bucket
        self._client: Any = boto3.client(
            "s3",
            endpoint_url=settings.storage_endpoint,
            aws_access_key_id=settings.storage_access_key,
            aws_secret_access_key=settings.storage_secret_key,
            region_name=settings.storage_region,
            config=Config(signature_version="s3v4"),
        )

    # --- lifecycle ---

    def _ensure_bucket_sync(self) -> None:
        try:
            self._client.head_bucket(Bucket=self._bucket)
        except ClientError:
            self._client.create_bucket(Bucket=self._bucket)

    async def ensure_bucket(self) -> None:
        try:
            await asyncio.to_thread(self._ensure_bucket_sync)
        except (BotoCoreError, ClientError) as exc:
            raise StorageError(f"could not reach object storage: {exc}") from exc

    async def health(self) -> tuple[bool, str]:
        try:
            await asyncio.to_thread(self._client.head_bucket, Bucket=self._bucket)
        except Exception as exc:
            return False, f"{type(exc).__name__}: {exc}"
        return True, f"bucket {self._bucket!r} reachable"

    # --- objects ---

    async def put(self, key: str, data: bytes, *, content_type: str | None = None) -> StoredObject:
        def _put() -> None:
            self._client.put_object(
                Bucket=self._bucket,
                Key=key,
                Body=data,
                ContentType=content_type or "application/octet-stream",
            )

        try:
            await asyncio.to_thread(_put)
        except (BotoCoreError, ClientError) as exc:
            raise StorageError(f"could not store {key}: {exc}") from exc
        return StoredObject(key=key, size_bytes=len(data))

    async def get(self, key: str) -> bytes:
        def _get() -> bytes:
            response = self._client.get_object(Bucket=self._bucket, Key=key)
            body: bytes = response["Body"].read()
            return body

        try:
            return await asyncio.to_thread(_get)
        except (BotoCoreError, ClientError) as exc:
            raise StorageError(f"could not read {key}: {exc}") from exc

    async def delete(self, key: str) -> None:
        try:
            await asyncio.to_thread(self._client.delete_object, Bucket=self._bucket, Key=key)
        except (BotoCoreError, ClientError) as exc:
            # A missing object is the desired end state, not a failure.
            logger.warning("could not delete %s: %s", key, exc)

    async def presigned_put(self, key: str, *, expires_seconds: int = 900) -> str:
        """A short-lived URL the client uploads to directly.

        Large PDFs should not stream through the API process just to be handed
        to storage.
        """

        def _sign() -> str:
            url: str = self._client.generate_presigned_url(
                "put_object",
                Params={"Bucket": self._bucket, "Key": key},
                ExpiresIn=expires_seconds,
            )
            return url

        try:
            return await asyncio.to_thread(_sign)
        except (BotoCoreError, ClientError) as exc:
            raise StorageError(f"could not sign an upload for {key}: {exc}") from exc

    async def presigned_get(self, key: str, *, expires_seconds: int = 900) -> str:
        def _sign() -> str:
            url: str = self._client.generate_presigned_url(
                "get_object",
                Params={"Bucket": self._bucket, "Key": key},
                ExpiresIn=expires_seconds,
            )
            return url

        try:
            return await asyncio.to_thread(_sign)
        except (BotoCoreError, ClientError) as exc:
            raise StorageError(f"could not sign a download for {key}: {exc}") from exc


@lru_cache
def _store_for(
    endpoint: str, bucket: str, access_key: str, secret_key: str, region: str
) -> ObjectStore:
    return ObjectStore(
        Settings.model_construct(
            storage_endpoint=endpoint,
            storage_bucket=bucket,
            storage_access_key=access_key,
            storage_secret_key=secret_key,
            storage_region=region,
        )
    )


def get_store(settings: Settings) -> ObjectStore:
    """One client per distinct storage configuration.

    Keyed on the fields that matter rather than on Settings itself, which is a
    Pydantic model and therefore unhashable — caching on it raised a 500 on the
    first real upload.
    """
    return _store_for(
        settings.storage_endpoint,
        settings.storage_bucket,
        settings.storage_access_key,
        settings.storage_secret_key,
        settings.storage_region,
    )
