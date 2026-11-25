"""One isolated inbox per operator-assisted scan."""

import asyncio
import os
import secrets
import time
import uuid
from dataclasses import dataclass, field
from pathlib import Path

from fastapi import APIRouter, Header, HTTPException
from fastapi.responses import Response

from scan_agent.config import Config


@dataclass
class ArmedScan:
    directory: Path
    secret: str
    expires: float
    observed: tuple | None = None
    stable_since: float = field(default_factory=time.monotonic)


def assisted_routes(config: Config, available) -> APIRouter:
    router = APIRouter()
    sessions: dict[uuid.UUID, ArmedScan] = {}

    @router.post("/arm")
    async def arm(response: Response):
        if not available():
            raise HTTPException(409, "Assisted scanning is unavailable on this workstation.")
        now = time.monotonic()
        for key, session in list(sessions.items()):
            if session.expires <= now:
                sessions.pop(key)
                if not any(session.directory.iterdir()):
                    session.directory.rmdir()
        capture = uuid.uuid4()
        directory = Path(config.spool_dir).expanduser() / "assisted" / str(capture)
        directory.mkdir(parents=True, mode=0o700, exist_ok=False)
        try:
            process = await asyncio.create_subprocess_exec(
                "/usr/bin/open", "-a", "/Applications/Brother iPrint&Scan.app",
                stdout=asyncio.subprocess.DEVNULL, stderr=asyncio.subprocess.DEVNULL,
            )
            opened = await process.wait() == 0
        except OSError:
            opened = False
        session = ArmedScan(directory, secrets.token_urlsafe(32), now + 600)
        sessions[capture] = session
        response.headers["Cache-Control"] = "no-store"
        return {"captureId": str(capture), "secret": session.secret, "directory": str(directory), "appOpened": opened}

    @router.get("/arm/{capture}")
    async def collect(capture: uuid.UUID, x_scanner_token: str = Header(default="")):
        session = sessions.get(capture)
        if not session or not secrets.compare_digest(x_scanner_token.encode(), session.secret.encode()):
            raise HTTPException(404, "Scan session is unavailable.")
        now = time.monotonic()
        if now >= session.expires:
            raise HTTPException(410, "Scan session expired. Upload the saved PDF to the case.")
        files = [file for file in session.directory.iterdir()
                 if file.suffix.lower() == ".pdf" and not file.is_symlink() and file.is_file()]
        if len(files) > 1:
            raise HTTPException(409, "Save only one PDF per scan or upload the files separately.")
        if not files:
            session.observed = None
            return Response(status_code=204)
        file = files[0]
        try:
            stat = file.stat()
            stamp = (file.name, stat.st_size, stat.st_mtime_ns, stat.st_ino)
            if stamp != session.observed:
                session.observed, session.stable_since = stamp, now
            if now - session.stable_since < 1 or not stat.st_size:
                return Response(status_code=204)
            if stat.st_size > 100 * 1024 * 1024:
                raise HTTPException(413, "The saved PDF exceeds 100 MB.")
            with os.fdopen(os.open(file, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as stream:
                opened = os.fstat(stream.fileno())
                if opened.st_ino != stat.st_ino:
                    return Response(status_code=204)
                data = stream.read(stat.st_size + 1)
                current = os.fstat(stream.fileno())
            if (current.st_size, current.st_mtime_ns, current.st_ino) != stamp[1:] or len(data) != stat.st_size:
                session.observed = None
                return Response(status_code=204)
        except OSError:
            return Response(status_code=204)
        if not data.startswith(b"%PDF-") or not data[-2048:].rstrip().endswith(b"%%EOF"):
            return Response(status_code=204)
        return Response(data, media_type="application/pdf", headers={"Cache-Control": "no-store"})

    return router
