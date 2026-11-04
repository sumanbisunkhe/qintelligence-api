"""Optional push of captured scans into the EDI backend.

The Spring Boot side exposes POST /api/v1/documents and accepts a multipart
file upload plus an optional "documentType" form field. When EDI_UPLOAD_ENABLED
is on (or a per-request "upload_url" is supplied), the agent forwards the scan
there and returns the server's document id so callers can poll for extraction.
"""

from __future__ import annotations

import json
from typing import Any, Dict, Optional

import httpx


def _parse_response(text: str, status_code: int) -> Dict[str, Any]:
    if status_code >= 300:
        raise RuntimeError(f"EDI backend rejected upload (HTTP {status_code}): {text[:500]}")
    try:
        payload = json.loads(text)
    except json.JSONDecodeError as exc:
        raise RuntimeError(f"Unexpected response from EDI backend: {text[:500]}") from exc
    return payload


async def upload_to_edi(
    url: str,
    data: bytes,
    mime: str,
    filename: str,
    document_type: str,
    timeout: float = 120.0,
    claim_id: str | None = None,
    chunk_index: int | None = None,
    bearer_token: str = "",
) -> Dict[str, Any]:
    """Posts a scanned file to the EDI backend and returns its ApiResponse JSON.

    Option B (chunked claims): every chunk of one user's claim shares the same
    ``claim_id``; the backend numbers chunks via ``chunk_index`` (1-based).
    """
    form: Dict[str, Any] = {"documentType": document_type}
    if claim_id:
        form["claimId"] = claim_id
    if chunk_index is not None:
        form["chunkIndex"] = str(chunk_index)
    async with httpx.AsyncClient(timeout=timeout) as client:
        response = await client.post(
            url,
            headers={"Authorization": "Bearer " + bearer_token} if bearer_token else {},
            files={"file": (filename, data, mime)},
            data=form,
        )
    payload = _parse_response(response.text, response.status_code)
    result = payload.get("data") or {}
    return {
        "documentId": result.get("documentId"),
        "claimId": result.get("claimId") or claim_id,
        "chunkIndex": result.get("chunkIndex", chunk_index),
        "status": result.get("status"),
        "statusUrl": result.get("statusUrl"),
        "extractedUrl": result.get("extractedUrl"),
        "claimUrl": result.get("claimUrl"),
        "claimExtractedUrl": result.get("claimExtractedUrl"),
        "message": payload.get("message"),
    }