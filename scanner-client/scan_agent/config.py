"""Runtime configuration for the local scan agent.

Every value can be overridden through environment variables (or a .env file,
which is loaded via python-dotenv before the app starts). Keeping settings in
the environment makes the agent easy to package and to tune per workstation.
"""

import os
import sys
from dataclasses import dataclass, field
from pathlib import Path

from dotenv import load_dotenv

ENV_FILE = Path(__file__).resolve().parent.parent / ".env"

# Must load before the dataclass defaults below are evaluated: the fields hold
# `os.getenv(...)` values computed at import time, so the .env has to be in the
# environment first or every setting silently falls back to the built-in
# defaults.
load_dotenv(ENV_FILE, override=False)


def _env_bool(name: str, default: bool) -> bool:
    value = os.getenv(name)
    if value is None:
        return default
    return value.strip().lower() in {"1", "true", "yes", "on"}


def _env_int(name: str, default: int) -> int:
    value = os.getenv(name)
    if value is None or not value.strip():
        return default
    try:
        return int(value)
    except ValueError:
        return default


@dataclass(frozen=True)
class Config:
    # HTTP server the web frontend talks to.
    host: str = os.getenv("SCANNER_HOST", "127.0.0.1")
    spool_dir: str = os.getenv("SCANNER_SPOOL_DIR", str(Path.home() / ".qscan" / "captures"))
    token: str = os.getenv("SCANNER_TOKEN", "")
    button_assign_case: bool = _env_bool("SCANNER_BUTTON_ASSIGN_CASE", sys.platform == "darwin" and os.getenv("SCANNER_DRIVER") == "folder")
    button_auto_upload: bool = _env_bool("SCANNER_BUTTON_AUTO_UPLOAD", False)
    button_upload_url: str = os.getenv("SCANNER_BUTTON_UPLOAD_URL", "http://localhost:8080/api/v1/scanner/documents")
    button_upload_token: str = os.getenv("SCANNER_UPLOAD_TOKEN", "")
    edi_bearer_token: str = os.getenv("EDI_BEARER_TOKEN", "")
    port: int = _env_int("SCANNER_PORT", 8000)

    # Driver selection: "auto" | "twain" | "wia" | "sane" | "scanimage" | "folder" | "mock".
    #   twain -> Windows TWAIN (pytwain, requires a TWAIN driver + scanner)
    #   wia   -> Windows Image Acquisition (comtypes, uses the WIA driver)
    #   sane  -> Linux SANE (python-sane, requires sane-utils installed)
    #   mock  -> in-memory synthetic scan, useful for dev/testing
    driver: str = os.getenv("SCANNER_DRIVER", "auto")
    # When auto detection of a native driver fails, fall back to mock mode so
    # the API stays up (set SCANNER_FALLBACK_TO_MOCK=false to error instead).
    fallback_to_mock: bool = _env_bool("SCANNER_FALLBACK_TO_MOCK", False)

    # Defaults applied to any /scan request that omits these fields.
    resolution: int = _env_int("SCANNER_DEFAULT_DPI", 300)
    color_mode: str = os.getenv("SCANNER_DEFAULT_COLOR_MODE", "color")
    format: str = os.getenv("SCANNER_DEFAULT_FORMAT", "jpg")
    pages: int = _env_int("SCANNER_DEFAULT_PAGES", 1)
    auto_feed: bool = _env_bool("SCANNER_DEFAULT_AUTO_FEED", False)

    # Optional direct push into the EDI backend after each capture. Web clients
    # can also pass "upload_url" per request to override this default.
    edi_upload_enabled: bool = _env_bool("EDI_UPLOAD_ENABLED", False)
    edi_upload_url: str = os.getenv(
        "EDI_UPLOAD_URL", "http://localhost:8080/api/v1/documents"
    )
    edi_upload_document_type: str = os.getenv(
        "EDI_UPLOAD_DOCUMENT_TYPE", "MISCELLANEOUS"
    )
    # Per-chunk upload timeout. 10-page grayscale chunks upload in seconds on
    # LAN, but 120s covers slow links without hanging forever like no-timeout.
    edi_upload_timeout: float = float(os.getenv("EDI_UPLOAD_TIMEOUT", "120"))

    # CORS origins allowed by the local server. The web frontend is served from
    # a different origin (localhost:3000 / the deployed app), so it must be
    # allowed to call this machine's localhost:8000.
    cors_origins: tuple = field(
        default_factory=lambda: tuple(
            o.strip()
            for o in os.getenv("SCANNER_CORS_ORIGINS", "http://localhost:5173,http://127.0.0.1:5173").split(",")
            if o.strip()
        )
    )
