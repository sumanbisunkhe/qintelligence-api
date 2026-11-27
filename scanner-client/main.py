"""FastAPI entry point for the local scan agent.

Run with:
    pip install -r requirements.txt
    python main.py

The agent exposes an HTTP API on http://localhost:8000 that the React frontend
calls to trigger a scanner capture on the client's machine:

    POST /scan      -> triggers the hardware driver, returns base64 (and PDF)
    POST /scan/queue-> scans N documents one after another, uploading each
    GET  /sources   -> lists available scanner devices
    GET  /health    -> liveness probe

Optionally the agent can forward the captured file directly into this project's
Spring Boot backend (POST /api/v1/documents), so the whole pipeline is:
    scanner -> local agent -> EDI backend (OCR + extraction).
"""

from __future__ import annotations

import asyncio
import base64
import hashlib
import hmac
import time
import logging
from contextlib import asynccontextmanager
import httpx
import uuid
import secrets
import sys
import os
from pathlib import Path
import threading
from datetime import datetime, timezone
from typing import Any, Dict, List, Optional

from dotenv import load_dotenv
from fastapi import FastAPI, WebSocket, WebSocketDisconnect, Request, UploadFile, File
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse, Response
from pydantic import BaseModel, Field
from PIL import Image

from scan_agent import __version__
from scan_agent.spool import CaptureSpool
from scan_agent.assisted import assisted_routes
from scan_agent.config import ENV_FILE, Config
from scan_agent.edi_uploader import upload_to_edi
from scan_agent.imaging import MIME, encode_pages, page_base64, to_base64
from scan_agent.providers import (
    BaseProvider,
    ScanOptions,
    ScanError,
    build_provider,
)

load_dotenv(ENV_FILE, override=False)

config = Config()
if len(config.token) < 32:
    raise RuntimeError("SCANNER_TOKEN must contain at least 32 characters")
if "*" in config.cors_origins:
    raise RuntimeError("SCANNER_CORS_ORIGINS must list explicit trusted origins")
if config.host not in {"127.0.0.1", "localhost", "::1"}:
    raise RuntimeError("Scanner agent must bind to loopback")
scan_lock = threading.Lock()
spool = CaptureSpool(config.spool_dir, config.token)
provider: BaseProvider = build_provider(config.driver, config.fallback_to_mock)

# In-memory "continuous" batch sessions keyed by session id -> {"documents": [...], "created": iso}.
# Each document is added with a single capture via POST /scan/batch/{id}/add, so the
# operator can scan as many documents as they like without knowing the count up front.
batch_sessions: Dict[str, Dict[str, Any]] = {}

# The batch session the UI most recently opened (via POST /scan/batch). The
# scanner's physical "Scan" button handler hits POST /scan/button; if a session
# is active we append the capture into it, otherwise it falls back to a plain
# single scan. Set to None when a session is finished/discarded so the button
# no longer targets a stale batch.
current_batch_session: Optional[str] = None

async def upload_button_captures():
    """Only button-ingested captures enter this queue; browser scans stay manual."""
    for capture in spool.pending(automatic=True):
        try:
            data, mime = spool.read(capture['id'])
            async with httpx.AsyncClient(timeout=120) as client:
                response = await client.post(config.button_upload_url,
                    headers={'Idempotency-Key': capture['id'],
                             **({'Authorization': 'Bearer ' + config.button_upload_token} if config.button_upload_token else {})},
                    files={'file': (capture['filename'] or 'button-scan.pdf', data, mime)},
                    data={'documentType': config.edi_upload_document_type})
                response.raise_for_status()
                result = response.json()
                if not result.get('data', {}).get('documentId'):
                    raise ValueError('Upload did not confirm a document ID')
            spool.acknowledge(capture['id'])
        except httpx.HTTPStatusError as error:
            logging.getLogger(__name__).warning('Button upload pending: backend HTTP %s; will retry', error.response.status_code)
        except Exception:
            # Keep encrypted bytes and stable retry key; never log patient data or credentials.
            logging.getLogger(__name__).warning('Button upload pending; will retry')


async def button_upload_worker():
    while True:
        await upload_button_captures()
        await asyncio.sleep(15)


@asynccontextmanager
async def lifespan(app):
    task = None
    watcher = None
    if config.button_auto_upload:
        task = asyncio.create_task(button_upload_worker())
    watch_directory = os.getenv("SCANNER_WATCH_DIR") or os.getenv("CC4_WATCH_DIR")
    if config.button_assign_case and watch_directory and Path(watch_directory).expanduser().is_dir():
        watcher = await asyncio.create_subprocess_exec(
            sys.executable, str(Path(__file__).with_name("cc4_watcher.py")),
            env={**os.environ, "SCANNER_AGENT_URL": f"http://127.0.0.1:{config.port}"},
        )
    try:
        yield
    finally:
        if watcher and watcher.returncode is None:
            watcher.terminate()
            await watcher.wait()
        if task:
            task.cancel()
            try:
                await task
            except asyncio.CancelledError:
                pass


app = FastAPI(
    lifespan=lifespan,
    title="EDI Scan Agent",
    description="Local TWAIN/SANE scan bridge for the EDI document system.",
    version=__version__,
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=list(config.cors_origins),
    allow_credentials=False,
    allow_methods=["GET", "POST", "DELETE", "OPTIONS"],
    allow_headers=["*"],
)


def accepts_scan_credential(request: Request, token: str) -> bool:
    if request.method == "POST" and request.url.path in {"/scan", "/arm"}:
        action = "scan"
    elif request.method == "GET" and (request.url.path == "/scan-inbox" or request.url.path.startswith("/scan-inbox/")):
        action = "inbox"
    elif request.method == "DELETE" and request.url.path.startswith("/pending/"):
        action = "ack:" + request.url.path.removeprefix("/pending/")
    else:
        return False
    parts = token.split(".")
    if len(parts) != 5 or parts[0] != "v1" or parts[2] != action:
        return False
    try:
        remaining = int(parts[1]) - int(time.time())
    except ValueError:
        return False
    if remaining < 0 or remaining > 60:
        return False
    payload = ".".join(parts[:4]).encode()
    digest = hmac.new(config.token.encode(), payload, hashlib.sha256).digest()
    expected = base64.urlsafe_b64encode(digest).rstrip(b"=")
    return hmac.compare_digest(parts[4].encode(), expected)


@app.middleware("http")
async def authorize_agent(request: Request, call_next):
    origin = request.headers.get("origin")
    if origin and origin not in config.cors_origins:
        return JSONResponse(status_code=403, content={"message": "Origin is not trusted"})
    session_read = request.method == "GET" and request.url.path.startswith("/arm/")
    if request.method != "OPTIONS" and request.url.path != "/health" and not session_read:
        token = request.headers.get("x-scanner-token", "")
        if not secrets.compare_digest(token.encode(), config.token.encode()):
            if not accepts_scan_credential(request, token):
                return JSONResponse(status_code=401, content={"message": "Scanner pairing required"})
            request.state.prompted_scan_credential = True
    return await call_next(request)


def locked_scan(options):
    if not scan_lock.acquire(blocking=False):
        raise ScanError("Scanner is busy with another capture")
    try:
        return provider.scan(options)
    finally:
        scan_lock.release()


class ConnectionManager:
    """Tracks active browser WebSocket clients so we can push realtime events
    (e.g. a physical-button or batch scan) without the UI polling."""

    def __init__(self) -> None:
        self.active_connections: List[WebSocket] = []

    async def connect(self, websocket: WebSocket) -> None:
        await websocket.accept()
        self.active_connections.append(websocket)

    def disconnect(self, websocket: WebSocket) -> None:
        if websocket in self.active_connections:
            self.active_connections.remove(websocket)

    async def broadcast(self, event_type: str, data: Dict[str, Any]) -> None:
        payload = {"event": event_type, "data": data}
        for connection in list(self.active_connections):
            try:
                await connection.send_json(payload)
            except Exception:
                self.disconnect(connection)


notifier = ConnectionManager()


@app.websocket("/ws")
async def websocket_endpoint(websocket: WebSocket) -> None:
    """WebSocket endpoint the browser (and any client) subscribes to for
    realtime scan events. Each connected client receives JSON like:
        {"event": "PHYSICAL_BUTTON_SCAN", "data": {...}}
    """
    origin = websocket.headers.get("origin")
    token = websocket.headers.get("x-scanner-token", "")
    if (origin and origin not in config.cors_origins) or not secrets.compare_digest(token, config.token):
        await websocket.close(code=1008)
        return
    await notifier.connect(websocket)
    try:
        while True:
            await websocket.receive_text()
    except WebSocketDisconnect:
        notifier.disconnect(websocket)


class ScanRequest(BaseModel):
    source: Optional[str] = None
    resolution: Optional[int] = Field(default=None, ge=50, le=1200, description="DPI")
    color_mode: Optional[str] = Field(
        default=None, description="color | grayscale | bw"
    )
    format: Optional[str] = Field(default=None, description="jpg | png | pdf")
    pages: Optional[int] = Field(default=None, ge=1, le=100)
    show_ui: bool = False
    auto_feed: Optional[bool] = None
    document_type: Optional[str] = None
    upload_url: Optional[str] = None
    upload: Optional[bool] = None
    # Option B (chunked claims): chunks sharing one claim_id belong to one
    # user's multi-page claim (e.g. 5 x 10 pages = 50 pages). chunk_index is
    # 1-based; when omitted the server auto-numbers per claim.
    claim_id: Optional[str] = None
    chunk_index: Optional[int] = Field(default=None, ge=1, description="1-based chunk order in claim")
    upload_timeout: Optional[float] = Field(default=None, ge=5, le=600, description="Upload timeout seconds")


class ScanQueueRequest(ScanRequest):
    """Extends the single-scan request with the number of documents to capture."""
    count: int = Field(default=1, ge=1, le=100, description="Number of documents to scan")


def uses_assisted_scan():
    return sys.platform == "darwin" and provider.name == "folder" and not config.button_assign_case


app.include_router(assisted_routes(config, uses_assisted_scan))


@app.get("/health")
async def health() -> Dict[str, Any]:
    return {
        "status": "ok",
        "agent": "edi-scan-agent",
        "version": __version__,
        "provider": provider.name,
        "assistedScan": uses_assisted_scan(),
        "scanInbox": config.button_assign_case,
        "automaticButtonUpload": config.button_auto_upload,
        "time": datetime.now(timezone.utc).isoformat(),
    }


@app.get("/button/status")
async def button_status():
    result = {"automaticUpload": config.button_auto_upload,
              "uploadCredentialConfigured": len(config.button_upload_token) >= 32,
              "queued": len(spool.pending(automatic=True)), "backend": "not_configured"}
    if config.button_auto_upload:
        try:
            async with httpx.AsyncClient(timeout=5) as client:
                response = await client.get(config.button_upload_url.rsplit('/', 1)[0] + '/health',
                    headers={'Authorization': 'Bearer ' + config.button_upload_token} if config.button_upload_token else {})
                result['backend'] = 'ready' if response.status_code == 200 else f'HTTP {response.status_code}'
        except httpx.HTTPError as error:
            result['backend'] = 'unreachable'
            result['connectionError'] = type(error).__name__
    return result


@app.get("/sources")
def sources() -> Dict[str, Any]:
    try:
        names = provider.list_sources()
    except Exception as exc:  # pragma: no cover - hardware dependent
        return JSONResponse(status_code=500, content={"message": str(exc)})
    return {"provider": provider.name, "sources": names}


def _scan_options(req: ScanRequest) -> ScanOptions:
    return ScanOptions(
        source=req.source,
        resolution=req.resolution or config.resolution,
        color_mode=req.color_mode or config.color_mode,
        pages=req.pages or config.pages,
        show_ui=req.show_ui,
        auto_feed=config.auto_feed if req.auto_feed is None else req.auto_feed,
    )


def _upload_enabled(req: ScanRequest) -> bool:
    return req.upload if req.upload is not None else config.edi_upload_enabled


async def _capture_and_upload(
    req: ScanRequest, tag: str = "", event_type: str = "SCAN_COMPLETE",
    claim_id: Optional[str] = None, chunk_index: Optional[int] = None,
) -> Dict[str, Any]:
    """Scans a single document (one capture) and optionally uploads it to EDI.

    ``claim_id``/``chunk_index`` explicitly passed by batch/queue callers win;
    otherwise the request's own claim_id/chunk_index is used, and a fresh
    claim_id is minted for a lone upload so every document belongs to a claim.
    Returns a dict describing the result; never raises for upload failures (those
    are reported in the payload so one bad upload doesn't abort a queue). On
    success the result is also broadcast to any subscribed WebSocket clients.
    """
    if req.upload_url and req.upload_url != config.edi_upload_url:
        raise ScanError("Upload destination cannot be overridden")
    fmt = req.format or config.format
    if fmt not in MIME:
        raise ScanError(f"Unsupported output format: {fmt}")

    images: List[Image.Image] = await asyncio.to_thread(
        locked_scan, _scan_options(req)
    )
    data, mime, page_count = encode_pages(images, fmt, _scan_options(req).resolution)
    recovery_id = spool.save(data, mime, page_count, deduplicate=req.upload is not False)

    display = "pdf" if fmt == "pdf" else fmt
    stamp = datetime.now(timezone.utc).strftime("%Y%m%d-%H%M%S")
    file_name = f"scan{tag}-{stamp}.{display}"

    # Resolve claim grouping before capture so even a failed upload still
    # reports which claim/chunk this capture belongs to.
    resolved_claim = claim_id or req.claim_id or uuid.uuid4().hex
    resolved_chunk = chunk_index if chunk_index is not None else req.chunk_index

    result: Dict[str, Any] = {
        "status": "success",
        "provider": provider.name,
        "automaticButtonUpload": config.button_auto_upload,
        "format": fmt,
        "mime": mime,
        "pages": page_count,
        "file_name": file_name,
        "claim_id": resolved_claim,
        "chunk_index": resolved_chunk,
        "captureId": recovery_id,
        "file_base64": to_base64(data),
        "page_base64": page_base64(images),
    }

    if _upload_enabled(req):
        upload_url = req.upload_url or config.edi_upload_url
        document_type = req.document_type or config.edi_upload_document_type
        timeout = req.upload_timeout or config.edi_upload_timeout
        try:
            uploaded = await upload_to_edi(
                upload_url, data, mime, file_name, document_type,
                timeout=timeout, claim_id=resolved_claim, chunk_index=resolved_chunk,
                bearer_token=config.edi_bearer_token,
            )
            # Backend is authoritative for numbering; adopt what it returns.
            if uploaded.get("claimId"):
                result["claim_id"] = uploaded["claimId"]
            if uploaded.get("chunkIndex") is not None:
                result["chunk_index"] = uploaded["chunkIndex"]
            result["uploaded"] = {"to": upload_url, **uploaded}
        except Exception as exc:
            result["uploaded"] = {"to": upload_url, "error": str(exc)}

    await notifier.broadcast(
        event_type,
        {
            "status": result["status"],
            "provider": result["provider"],
            "file_name": result["file_name"],
            "format": result["format"],
            "mime": result["mime"],
            "pages": result["pages"],
            "claim_id": result.get("claim_id"),
            "chunk_index": result.get("chunk_index"),
            "file_base64": result["file_base64"],
            "page_base64": result["page_base64"],
            "uploaded": result.get("uploaded") or {},
        },
    )

    return result


@app.post("/scan")
async def scan(req: ScanRequest, request: Request):
    if getattr(request.state, "prompted_scan_credential", False):
        req.upload = False
    try:
        return await _capture_and_upload(req)
    except ScanError as exc:
        return JSONResponse(status_code=422, content={"message": str(exc), "status": "error"})
    except Exception as exc:  # pragma: no cover
        return JSONResponse(
            status_code=500, content={"message": f"Scan failed: {exc}", "status": "error"}
        )


@app.post("/scan/button")
async def scan_button(req: ScanRequest):
    """Handles the scanner's physical "Scan" button press.

    The Brother driver handles the button internally via ControlCenter4 (CC4),
    which saves a file into the CC4 "Scan" folder. cc4_watcher.py detects that
    file and POSTs here. If the UI has a batch session open (POST /scan/batch)
    the capture is appended to that session so it shows up in the running batch;
    otherwise it falls back to a single capture + upload, identical to POST /scan.
    Either way the result is broadcast to WebSocket clients.
    """
    session_id = current_batch_session
    if session_id is not None and session_id in batch_sessions:
        session = batch_sessions[session_id]
        try:
            result = await _capture_and_upload(
                req, tag=f"-btn{len(session['documents']) + 1:02d}",
                event_type="PHYSICAL_BUTTON_BATCH_SCAN",
                claim_id=session.get("claim_id") or req.claim_id,
                chunk_index=(len(session["documents"]) + 1) if req.chunk_index is None else req.chunk_index,
            )
        except ScanError as exc:
            return JSONResponse(status_code=422, content={"message": str(exc), "status": "error"})
        except Exception as exc:  # pragma: no cover
            return JSONResponse(status_code=500, content={"message": f"Scan failed: {exc}", "status": "error"})
        batch_sessions[session_id]["documents"].append(result)
        summary = _session_summary(batch_sessions[session_id])
        summary["sessionId"] = session_id
        summary["last"] = result
        summary["fromButton"] = True
        return summary
    try:
        return await _capture_and_upload(req, tag="-btn", event_type="PHYSICAL_BUTTON_SCAN")
    except ScanError as exc:
        return JSONResponse(status_code=422, content={"message": str(exc), "status": "error"})
    except Exception as exc:  # pragma: no cover
        return JSONResponse(
            status_code=500, content={"message": f"Scan failed: {exc}", "status": "error"}
        )


@app.post("/scan/queue")
async def scan_queue(req: ScanQueueRequest):
    """Scans `count` documents one after another, uploading each separately.

    Option B: the whole queue shares one claim_id (one user's multi-chunk
    claim), chunk_index 1..N. Each document is a single capture so the operator
    can swap the paper on the flatbed between captures.
    """
    count = max(1, req.count)
    claim_id = req.claim_id or uuid.uuid4().hex
    try:
        results: List[Dict[str, Any]] = []
        uploaded_count = 0
        failed_count = 0
        for idx in range(1, count + 1):
            result = await _capture_and_upload(
                req, tag=f"-{idx:02d}", claim_id=claim_id,
                chunk_index=idx if req.chunk_index is None else req.chunk_index,
            )
            results.append(result)
            up = result.get("uploaded") or {}
            if up.get("documentId"):
                uploaded_count += 1
            else:
                failed_count += 1

        return {
            "status": "success",
            "provider": provider.name,
        "automaticButtonUpload": config.button_auto_upload,
            "claim_id": claim_id,
            "count": len(results),
            "uploaded_count": uploaded_count,
            "failed_count": failed_count,
            "documents": results,
        }
    except ScanError as exc:
        return JSONResponse(status_code=422, content={"message": str(exc), "status": "error"})
    except Exception as exc:  # pragma: no cover
        return JSONResponse(
            status_code=500, content={"message": f"Scan queue failed: {exc}", "status": "error"}
        )


@app.post("/scan/batch")
async def scan_batch_start(req: ScanRequest) -> Dict[str, Any]:
    """Starts a continuous batch session (= one claim in Option B).

    The operator does not need to know how many documents they will scan. A
    session is a list of captures, each uploaded separately as it is added,
    all sharing one claim_id (e.g. 5 x 10-page chunks = 50-page claim):
        POST /scan/batch               -> {"sessionId": "...", "claimId": "..."}
        POST /scan/batch/{id}/add      -> scans + uploads one document
        GET  /scan/batch/{id}          -> running totals + per-document results
        DELETE /scan/batch/{id}        -> discard the session
    """
    session_id = uuid.uuid4().hex
    claim_id = req.claim_id or uuid.uuid4().hex
    batch_sessions[session_id] = {
        "documents": [],
        "created": datetime.now(timezone.utc).isoformat(),
        "claim_id": claim_id,
        "request": req.model_dump(exclude_none=True),
    }
    global current_batch_session
    current_batch_session = session_id
    return {
        "status": "success",
        "sessionId": session_id,
        "claimId": claim_id,
        "documents": 0,
        "uploaded_count": 0,
        "failed_count": 0,
    }


def _session_summary(session: Dict[str, Any]) -> Dict[str, Any]:
    documents = session.get("documents", [])
    uploaded = sum(1 for d in documents if (d.get("uploaded") or {}).get("documentId"))
    summary: Dict[str, Any] = {
        "status": "success",
        "documents": len(documents),
        "uploaded_count": uploaded,
        "failed_count": len(documents) - uploaded,
    }
    if session.get("claim_id"):
        summary["claimId"] = session["claim_id"]
        summary["claim_id"] = session["claim_id"]
    return summary


@app.get("/scan/batch/{session_id}")
async def scan_batch_status(session_id: str) -> Any:
    session = batch_sessions.get(session_id)
    if session is None:
        return JSONResponse(status_code=404, content={"message": "Batch session not found", "status": "error"})
    summary = _session_summary(session)
    summary["sessionId"] = session_id
    summary["session_id"] = session_id
    summary["created"] = session.get("created")
    summary["documents"] = session.get("documents", [])
    return summary


@app.post("/scan/batch/{session_id}/add")
async def scan_batch_add(session_id: str, req: ScanRequest) -> Any:
    """Scans and uploads one more document into the session.

    Each capture becomes a separate EDI chunk sharing the session's claim_id.
    A blank/failed capture reports an error but does not end the session, so
    the operator can simply scan again.
    """
    session = batch_sessions.get(session_id)
    if session is None:
        return JSONResponse(status_code=404, content={"message": "Batch session not found", "status": "error"})

    idx = len(session["documents"]) + 1
    try:
        result = await _capture_and_upload(
            req, tag=f"-{idx:02d}", event_type="BATCH_ITEM_ADDED",
            claim_id=session.get("claim_id") or req.claim_id,
            chunk_index=idx if req.chunk_index is None else req.chunk_index,
        )
    except ScanError as exc:
        return JSONResponse(status_code=422, content={"message": str(exc), "status": "error"})
    except Exception as exc:  # pragma: no cover
        return JSONResponse(status_code=500, content={"message": f"Scan failed: {exc}", "status": "error"})

    session["documents"].append(result)
    summary = _session_summary(session)
    summary["sessionId"] = session_id
    summary["last"] = result
    return summary


@app.delete("/scan/batch/{session_id}")
async def scan_batch_delete(session_id: str) -> Any:
    global current_batch_session
    batch_sessions.pop(session_id, None)
    if current_batch_session == session_id:
        current_batch_session = None
    return {"status": "success", "deleted": True}


@app.get("/scan-inbox")
def scan_inbox(response: Response):
    response.headers["Cache-Control"] = "no-store"
    return spool.pending(inbox=True)


@app.get("/scan-inbox/{capture_id}")
def read_scan_inbox(capture_id: str):
    try:
        data, mime = spool.read(capture_id, inbox_only=True)
        return Response(content=data, media_type=mime, headers={"Cache-Control": "no-store"})
    except (KeyError, ValueError):
        return JSONResponse(status_code=404, content={"message": "Scan not found in the inbox"})


@app.get("/pending")
def pending_captures():
    return spool.pending()


@app.get("/pending/{capture_id}")
def read_pending(capture_id: str):
    try:
        data, mime = spool.read(capture_id)
        return Response(content=data, media_type=mime, headers={"Cache-Control": "no-store"})
    except (KeyError, ValueError):
        return JSONResponse(status_code=404, content={"message": "Pending capture not found"})


@app.delete("/pending/{capture_id}")
def acknowledge_pending(capture_id: str, request: Request):
    try:
        spool.acknowledge(capture_id, manual_only=getattr(request.state, "prompted_scan_credential", False))
        return Response(status_code=204)
    except ValueError:
        return JSONResponse(status_code=400, content={"message": "Invalid capture identifier"})


@app.post("/ingest")
async def ingest_acquired_file(file: UploadFile = File(...)):
    # Ingests the file already created by a printer; never starts a second scan.
    data = await file.read(100 * 1024 * 1024 + 1)
    if not data or len(data) > 100 * 1024 * 1024:
        return JSONResponse(status_code=413, content={"message": "Capture size exceeds limit"})
    if data.startswith(b"%PDF-"):
        if config.button_assign_case and not data[-2048:].rstrip().endswith(b"%%EOF"):
            return JSONResponse(status_code=409, content={"message": "The PDF is still being written"})
        mime = "application/pdf"
    else:
        try:
            import io
            with Image.open(io.BytesIO(data)) as image:
                if image.format not in {"PNG", "JPEG"}:
                    raise ValueError("Unsupported image")
                image.verify()
                mime = "image/png" if image.format == "PNG" else "image/jpeg"
        except Exception:
            return JSONResponse(status_code=400, content={"message": "Only PDF, PNG and JPEG are accepted"})
    automatic = config.button_auto_upload and not config.button_assign_case
    capture_id = spool.save(data, mime, 1, automatic=automatic, filename=file.filename, inbox=config.button_assign_case)
    return {"captureId": capture_id, "status": "QUEUED_FOR_UPLOAD" if automatic else "PENDING"}


if __name__ == "__main__":
    import uvicorn

    # Use the pure-Python HTTP parser even when an optional httptools
    # installation is importable but its native parser is unavailable.
    server_config = uvicorn.Config(app, host=config.host, port=config.port, http="h11")

    if "--gradle-managed" in sys.argv:
        import os
        from pathlib import Path

        class ManagedServer(uvicorn.Server):
            async def startup(self, sockets=None):
                await super().startup(sockets=sockets)
                if self.started and not self.should_exit:
                    ready_file = os.environ.get("EDI_SCANNER_READY_FILE")
                    if ready_file:
                        Path(ready_file).touch()

        ManagedServer(server_config).run()
    else:
        uvicorn.Server(server_config).run()
