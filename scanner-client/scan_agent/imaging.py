"""Encoding scanned PIL images into JPEG / PNG / PDF byte payloads.

The TWAIN/SANE drivers hand us raw PIL images; this module converts them into
the formats the web frontend and the EDI backend expect.
"""

from __future__ import annotations

import base64
import io
from typing import List

from PIL import Image

MIME = {"jpg": "image/jpeg", "jpeg": "image/jpeg", "png": "image/png", "pdf": "application/pdf"}


def _normalize_format(fmt: str | None) -> str:
    chosen = (fmt or "jpg").lower()
    if chosen == "jpeg":
        chosen = "jpg"
    if chosen not in MIME:
        raise ValueError(f"Unsupported output format: {fmt} (use jpg, png or pdf)")
    return chosen


def _page_bytes(image: Image.Image, fmt: str) -> bytes:
    if fmt == "pdf":
        raise ValueError("PDF is a multi-page document format, use encode_pages()")
    buffer = io.BytesIO()
    page = image.convert("RGB") if fmt == "jpg" and image.mode not in ("RGB", "L", "CMYK") else image
    if fmt == "jpg":
        page.save(buffer, format="JPEG", quality=90, dpi=(300, 300))
    else:  # png
        page.save(buffer, format="PNG", dpi=(300, 300))
    return buffer.getvalue()


def encode_pages(images: List[Image.Image], fmt: str | None, dpi: int = 300):
    """Encodes one or more page images into a single payload.

    Returns (bytes, mime, count). JPEG/PNG return the first page only; PDF
    bundles every page into one document, which is what the EDI processor eats.
    """
    fmt = _normalize_format(fmt)
    if not images:
        raise ValueError("No images provided")

    if fmt == "pdf":
        pages = [image.convert("RGB") for image in images]
        buffer = io.BytesIO()
        first, rest = pages[0], pages[1:]
        first.save(
            buffer,
            format="PDF",
            resolution=int(dpi),
            save_all=True,
            append_images=rest,
        )
        return buffer.getvalue(), MIME[fmt], len(pages)

    if len(images) > 1:
        raise ValueError("Multiple captured pages require PDF output; image output would lose pages")
    first = images[0]
    return _page_bytes(first, fmt), MIME[fmt], len(images)


def page_base64(images: List[Image.Image]) -> List[str]:
    """One base64-encoded JPEG per page for clients that want per-page blobs."""
    encoded = []
    for image in images:
        buffer = io.BytesIO()
        page = image.convert("RGB") if image.mode not in ("RGB", "L", "CMYK") else image
        page.save(buffer, format="JPEG", quality=90)
        encoded.append(base64.b64encode(buffer.getvalue()).decode("ascii"))
    return encoded


def to_base64(data: bytes) -> str:
    return base64.b64encode(data).decode("ascii")