"""Encrypted, persistent local recovery for acquired originals.

A strong workstation pairing token derives the encryption key. Rotating that
secret requires draining pending captures first. No document bytes are logged.
"""
import base64
import hashlib
import json
import os
import sqlite3
import time
import uuid
from contextlib import contextmanager
from pathlib import Path
from cryptography.fernet import Fernet


class CaptureSpool:
    def __init__(self, root: str, token: str):
        self.root = Path(root)
        self.root.mkdir(parents=True, exist_ok=True, mode=0o700)
        self.cipher = Fernet(base64.urlsafe_b64encode(hashlib.sha256(token.encode()).digest()))
        with self.connection() as db:
            db.execute("CREATE TABLE IF NOT EXISTS captures (id TEXT PRIMARY KEY, sha256 TEXT NOT NULL, mime TEXT NOT NULL, pages INTEGER NOT NULL, created_at REAL NOT NULL, state TEXT NOT NULL DEFAULT 'PENDING')")
            columns = {row[1] for row in db.execute("PRAGMA table_info(captures)")}
            if 'automatic' not in columns:
                db.execute("ALTER TABLE captures ADD COLUMN automatic INTEGER NOT NULL DEFAULT 0")
            if 'inbox' not in columns:
                db.execute("ALTER TABLE captures ADD COLUMN inbox INTEGER NOT NULL DEFAULT 0")
            if 'filename' not in columns:
                db.execute("ALTER TABLE captures ADD COLUMN filename TEXT")

    @contextmanager
    def connection(self):
        connection = sqlite3.connect(self.root / "captures.sqlite", timeout=10)
        try:
            with connection:
                yield connection
        finally:
            connection.close()

    def save(self, data: bytes, mime: str, pages: int, automatic=False, filename=None, inbox=False, deduplicate=True):
        digest = hashlib.sha256(data).hexdigest()
        with self.connection() as db:
            if deduplicate:
                existing = db.execute("SELECT id FROM captures WHERE sha256=? AND automatic=? AND inbox=? AND (state='PENDING' OR automatic=1 OR inbox=1)", (digest, int(automatic), int(inbox))).fetchone()
                if existing:
                    return existing[0]
            capture_id = str(uuid.uuid4())
            path = self.root / (capture_id + ".encrypted")
            with path.open("xb") as output:
                os.chmod(path, 0o600)
                output.write(self.cipher.encrypt(data))
                output.flush()
                os.fsync(output.fileno())
            db.execute("INSERT INTO captures(id,sha256,mime,pages,created_at,automatic,filename,inbox) VALUES (?,?,?,?,?,?,?,?)", (capture_id,digest,mime,pages,time.time(),int(automatic),filename,int(inbox)))
            return capture_id

    def pending(self, automatic=False, inbox=None):
        with self.connection() as db:
            db.row_factory = sqlite3.Row
            return [dict(row) for row in db.execute("SELECT id,mime,pages,created_at,filename FROM captures WHERE state='PENDING' AND automatic=? AND (? IS NULL OR inbox=?) ORDER BY created_at LIMIT 100", (int(automatic), inbox, inbox))]

    def read(self, capture_id: str, inbox_only=False):
        capture_id = str(uuid.UUID(capture_id))
        with self.connection() as db:
            row = db.execute("SELECT sha256,mime,state FROM captures WHERE id=? AND (?=0 OR inbox=1)", (capture_id, int(inbox_only))).fetchone()
        if not row or row[2] != 'PENDING':
            raise KeyError("Pending capture not found")
        data = self.cipher.decrypt((self.root / (capture_id + ".encrypted")).read_bytes())
        if hashlib.sha256(data).hexdigest() != row[0]:
            raise ValueError("Capture integrity check failed")
        return data, row[1]

    def acknowledge(self, capture_id: str, manual_only=False):
        capture_id = str(uuid.UUID(capture_id))
        with self.connection() as db:
            result = db.execute("UPDATE captures SET state='ACKNOWLEDGED' WHERE id=? AND (?=0 OR automatic=0)", (capture_id, int(manual_only)))
        if result.rowcount:
            (self.root / (capture_id + ".encrypted")).unlink(missing_ok=True)
