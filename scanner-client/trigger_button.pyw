"""DEPRECATED - do not use.

The Windows Still Image (STI) event path this script served was replaced by the
ControlCenter4 folder watcher (cc4_watcher.py). The Brother DCP-1510 driver
handles physical button presses internally via ControlCenter4 and never descends
STI events, so this trigger is never launched by the OS. It is kept only for
reference; button-triggered scans now flow through cc4_watcher.py -> POST
/scan/button -> WebSocket broadcast.

-------------------------------------------------------------------------------
(Original docstring preserved below.)
-------------------------------------------------------------------------------
Windowless trigger for the scanner's physical Scan button.

The still-image event monitor (see register_button_handler.bat) launches this
script whenever the button is pressed. It tells the running agent to capture +
upload via POST /scan/button, then exits. Written to run as a console-free .pyw
so no window flashes on the user's screen.

Every invocation is appended to button_trigger.log next to this file so we can
confirm Windows actually launches us on a button press and what arguments the
STI monitor passed.
"""

from __future__ import annotations

import os
import sys
import time
import traceback
import urllib.request
from pathlib import Path

AGENT = os.getenv("SCANNER_BUTTON_URL", "http://127.0.0.1:8000").rstrip("/")
PATH = "/scan/button"
LOG = Path(__file__).resolve().parent / "button_trigger.log"


def log(line: str) -> None:
    try:
        with LOG.open("a", encoding="utf-8") as fh:
            fh.write(f"{time.strftime('%Y-%m-%d %H:%M:%S')} {line}\n")
    except Exception:
        pass


def main() -> int:
    log(f"invoked args={sys.argv!r} cwd={os.getcwd()} python={sys.executable}")
    req = urllib.request.Request(
        AGENT + PATH,
        data=b"{}",
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=60) as resp:
            code = resp.status
            body_start = resp.read(200)
        log(f"POST {PATH} -> HTTP {code}: {body_start[:120]!r}")
        return 0
    except Exception as exc:
        log("POST failed: " + traceback.format_exc())
        return 1


if __name__ == "__main__":
    sys.exit(main())
