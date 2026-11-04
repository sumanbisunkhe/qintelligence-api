"""Watch printer-button output and ingest the acquired file without rescanning.
Run the scanner agent and this watcher in the background. Configure
CC4_WATCH_DIR and SCANNER_TOKEN in scanner-client/.env.
"""

from __future__ import annotations

import os
import time
import sqlite3
from contextlib import contextmanager
from pathlib import Path
from dotenv import load_dotenv

load_dotenv(Path(__file__).resolve().parent / ".env", override=False)

import requests
from watchdog.events import FileSystemEventHandler
from watchdog.observers import Observer

# Both names are accepted so existing Windows workstation setups keep working.
WATCH_DIR_VALUE = os.getenv('SCANNER_WATCH_DIR') or os.getenv('CC4_WATCH_DIR')
WATCH_DIR = Path(WATCH_DIR_VALUE).expanduser() if WATCH_DIR_VALUE else None

AGENT_URL = os.getenv(
    "SCANNER_AGENT_URL", "http://127.0.0.1:8000"
).rstrip("/")

SKIP_SUFFIXES = {".tmp", ".part", ".crdownload", ".partial"}


class ScanFolderHandler(FileSystemEventHandler):
    """Persist file notifications so agent outages and watcher restarts are recoverable."""
    def __init__(self, queue_path=None):
        self.queue_path = Path(queue_path or Path(os.getenv('SCANNER_SPOOL_DIR', str(Path.home() / '.qscan' / 'captures'))) / 'watcher.sqlite')
        self.queue_path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
        with self.connection() as db:
            db.execute('CREATE TABLE IF NOT EXISTS files (path TEXT PRIMARY KEY, state TEXT NOT NULL)')

    @contextmanager
    def connection(self):
        db = sqlite3.connect(self.queue_path, timeout=10)
        try:
            with db: yield db
        finally:
            db.close()

    def enqueue(self, path):
        file_path = Path(path)
        if file_path.suffix.lower() not in {'.pdf', '.png', '.jpg', '.jpeg'}:
            return
        with self.connection() as db:
            db.execute("INSERT INTO files(path,state) VALUES (?,'PENDING') ON CONFLICT(path) DO UPDATE SET state='PENDING'", (str(file_path),))

    def on_created(self, event):
        if not event.is_directory: self.enqueue(event.src_path)

    def on_moved(self, event):
        if not event.is_directory: self.enqueue(event.dest_path)

    def process_pending(self):
        with self.connection() as db:
            paths = [row[0] for row in db.execute("SELECT path FROM files WHERE state='PENDING'")]
        for path in paths:
            file_path = Path(path)
            try:
                # Ignore incomplete writes; retry on the next pass.
                size = file_path.stat().st_size
                time.sleep(1.5)
                if size <= 0 or file_path.stat().st_size != size: continue
                with file_path.open('rb') as source:
                    response = requests.post(AGENT_URL + '/ingest',
                        headers={'X-Scanner-Token': os.environ.get('SCANNER_TOKEN', '')},
                        files={'file': (file_path.name, source)}, timeout=60)
                    response.raise_for_status()
                with self.connection() as db:
                    db.execute("UPDATE files SET state='DELIVERED' WHERE path=?", (path,))
                print('Button scan saved to agent')
            except Exception:
                print('Button scan pending; will retry when the file and agent are available')


def main() -> int:
    if WATCH_DIR is None or not WATCH_DIR.is_dir():
        raise RuntimeError('Set SCANNER_WATCH_DIR in scanner-client/.env to the existing folder where your scanner software saves files')
    if len(os.getenv('SCANNER_TOKEN', '')) < 32:
        raise RuntimeError('Set SCANNER_TOKEN to the same pairing token as the local agent')
    print(f"CC4 watcher: watching {WATCH_DIR}")
    print(f"CC4 watcher: agent at {AGENT_URL}/ingest")

    handler = ScanFolderHandler()
    observer = Observer()
    observer.schedule(handler, str(WATCH_DIR), recursive=False)
    observer.start()
    try:
        while True:
            handler.process_pending()
            time.sleep(15)
    except KeyboardInterrupt:
        observer.stop()
    observer.join()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
