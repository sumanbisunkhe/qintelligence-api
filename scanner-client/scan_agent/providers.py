"""Scan sources for Windows, macOS, Linux, and mock setups.

All providers return vanilla PIL images so the rest of the agent never has to
care which driver produced the pixels.
"""

from __future__ import annotations

import os
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path
import time
from contextlib import contextmanager
from dataclasses import dataclass
from typing import List

from PIL import Image, ImageDraw

try:  # Pillow 9.2+
    from PIL.Image import Resampling
except ImportError:  # pragma: no cover - ancient Pillow
    Resampling = Image  # type: ignore[attr-defined]

# The pytwain / sane / WIA imports are slow and may not be installed on the
# machine running a mock setup, so they are loaded lazily inside the providers.

# WIA transfer formats (GUID strings used by the WIA.Item.Transfer method).
WIA_FMT_PNG = "{B96B3CAF-0728-11D3-9D7B-0000F81EF32E}"


def _load_twain():
    try:
        import twain

        return twain
    except ImportError as exc:  # pragma: no cover - depends on OS
        raise RuntimeError(
            "pytwain is not installed. Run: pip install pytwain"
        ) from exc


@dataclass
class ScanOptions:
    source: str | None = None      # scanner source name; None = default source
    resolution: int = 300          # DPI
    color_mode: str = "color"      # color | grayscale | bw
    pages: int = 1
    show_ui: bool = False
    auto_feed: bool = False


class ScanError(RuntimeError):
    """Raised when the scanner driver fails to capture a page."""


class BaseProvider:
    name = "base"

    def list_sources(self) -> List[str]:
        return []

    def scan(self, options: ScanOptions) -> List[Image.Image]:
        raise NotImplementedError

    def _pages(self, images: List[Image.Image], count: int) -> List[Image.Image]:
        """Loops a single-driver acquisition helper `count` times."""
        raise NotImplementedError


class FolderProvider(BaseProvider):
    """Use originals saved by vendor software, without a direct hardware driver."""
    name = "folder"

    def scan(self, options: ScanOptions) -> List[Image.Image]:
        raise ScanError("Folder mode cannot trigger hardware. Scan using your scanner app or physical button and save to SCANNER_WATCH_DIR.")


class TwainProvider(BaseProvider):
    """Windows TWAIN via pytwain (https://pypi.org/project/pytwain/).

    TWAIN requires a 32-bit or 64-bit Python build that matches your scanner
    driver; see the README for details. Capability setting is best-effort: if a
    scanner driver rejects a value we fall back to its own defaults rather than
    failing the whole scan.
    """

    name = "twain"

    def __init__(self):
        self._twain = None
        import platform

        if platform.system() != "Windows":  # pragma: no cover
            raise RuntimeError("TWAIN provider is only available on Windows")

    @property
    def twain(self):
        if self._twain is None:
            self._twain = _load_twain()
        return self._twain

    def list_sources(self) -> List[str]:
        twain = self.twain
        sm = twain.SourceManager(0)
        try:
            return sm.GetSourceNames()
        finally:
            sm.CloseSourceManager()

    def _set_capability(self, ss, capability, cap_type, value):
        twain = self.twain
        ss.SetCapability(capability, cap_type, *value)

    def _acquire_one(self, ssm, options: ScanOptions) -> Image.Image:
        twain = self.twain
        source_name = options.source or (ssm.GetSourceNames()[0] if ssm.GetSourceNames() else None)
        ss = ssm.OpenSource(source_name)
        try:
            try:
                self._set_capability(
                    ss, twain.ICAP_XRESOLUTION, twain.TWTY_FIX32, twain.Fix32(options.resolution)
                )
                self._set_capability(
                    ss, twain.ICAP_YRESOLUTION, twain.TWTY_FIX32, twain.Fix32(options.resolution)
                )
            except Exception:  # driver rejected DPI, keep default
                pass

            try:
                pixel_type = {"color": twain.TWPT_RGB, "grayscale": twain.TWPT_GRAY, "bw": twain.TWPT_BW}[
                    (options.color_mode or "color").lower()
                ]
                self._set_capability(ss, twain.ICAP_PIXELTYPE, twain.TWTY_UINT16, (pixel_type,))
            except Exception:  # unsupported color mode, keep driver default
                pass

            try:
                if options.auto_feed:
                    self._set_capability(ss, twain.ICAP_FEEDERENABLED, twain.TWTY_BOOL, (True,))
            except Exception:
                pass

            ss.RequestAcquire(0, 0)  # show UI = False, modal
            handle, count = ss.XferImageByCount(1)
            if handle is None:
                raise ScanError("No image returned by the scanner driver")
            dib = twain.DibFromHandle(handle, False)
            return twain.DibToPilImage(dib)
        finally:
            try:
                ss.CloseSource()
            except Exception:
                pass

    def scan(self, options: ScanOptions) -> List[Image.Image]:
        twain = self.twain
        ssm = twain.SourceManager(0)
        images: List[Image.Image] = []
        try:
            for _ in range(max(1, options.pages)):
                images.append(self._acquire_one(ssm, options))
        finally:
            try:
                ssm.CloseSourceManager()
            except Exception:
                pass
        return images


class ScanImageProvider(BaseProvider):
    """Direct hardware capture through the SANE command-line driver on macOS."""

    name = "scanimage"

    def _run(self, *args: str, timeout: int = 30) -> subprocess.CompletedProcess:
        executable = next((path for candidate in ("scanimage", "/opt/homebrew/bin/scanimage", "/usr/local/bin/scanimage")
                           if (path := shutil.which(candidate))), None)
        if not executable:
            raise ScanError("The macOS scanner driver is missing. Run brew install sane-backends, then check scanimage -L.")
        try:
            return subprocess.run([executable, *args], stdin=subprocess.DEVNULL, capture_output=True, text=True,
                                  errors="replace", timeout=timeout, env={**os.environ, "LC_ALL": "C"})
        except subprocess.TimeoutExpired as exc:
            raise ScanError("The scanner driver timed out. Check the scanner and try again.") from exc
        except OSError as exc:
            raise ScanError("Could not launch the scanner driver.") from exc

    @staticmethod
    def _check(result: subprocess.CompletedProcess) -> None:
        if result.returncode:
            lines = result.stderr.strip().splitlines()
            message = lines[-1] if lines else "The scanner driver returned an error."
            raise ScanError(message)

    def list_sources(self) -> List[str]:
        result = self._run("--formatted-device-list=%d%n")
        self._check(result)
        return [name.strip() for name in result.stdout.splitlines() if name.strip() and not name.startswith("test:")]

    def scan(self, options: ScanOptions) -> List[Image.Image]:
        devices = self.list_sources()
        if not devices:
            raise ScanError("No compatible scanner was detected. Check the USB connection and run scanimage -L on this Mac.")
        device = options.source or devices[0]
        if device not in devices:
            raise ScanError("The selected scanner is unavailable.")
        driver = self._run(f"--device-name={device}", "--help")
        self._check(driver)
        modes = {"color": "Color", "grayscale": "Gray", "bw": "Lineart"}
        mode = modes.get(options.color_mode.lower(), "Color")
        args = [f"--device-name={device}", "--format=png", f"--resolution={options.resolution}", f"--mode={mode}"]
        available_sources = re.search(r"^\s*--source\s+(.+?)(?:\s+\[[^\]]*\])?\s*$", driver.stdout, re.MULTILINE)
        sources = [source.strip() for source in available_sources[1].split("|")] if available_sources else []
        if options.auto_feed:
            feeder = next((source for source in sources if re.search(r"feeder|\badf\b", source, re.I)
                           and "duplex" not in source.lower()), None)
            if not feeder:
                feeder = next((source for source in sources if re.search(r"feeder|\badf\b", source, re.I)), None)
            if not feeder:
                raise ScanError("The scanner driver did not expose an automatic document feeder. Try scanning without the feeder.")
            args.append(f"--source={feeder}")
        else:
            flatbed = next((source for source in sources if "flatbed" in source.lower()), None)
            if flatbed:
                args.append(f"--source={flatbed}")

        with tempfile.TemporaryDirectory(prefix="qscan-") as directory:
            count = options.pages if options.auto_feed else 1
            pattern = str(Path(directory) / "page-%03d.png")
            result = self._run(*args, f"--batch={pattern}", f"--batch-count={count}", timeout=max(120, count * 30))
            pages = sorted(Path(directory).glob("page-*.png"))
            # SANE status 7 is an empty feeder. Complete pages already written are valid.
            if result.returncode == 7:
                if not pages:
                    raise ScanError("The feeder is empty. Load the document and try again.")
            else:
                self._check(result)
            if not pages:
                raise ScanError("The scanner did not return any pages.")
            images = []
            for page in pages:
                with Image.open(page) as image:
                    images.append(image.copy())
            return images


class SaneProvider(BaseProvider):
    """Linux SANE via python-sane (https://pypi.org/project/python-sane/).

    Requires sane-utils and the scanner backend installed on the machine:
        apt install sane-utils      # debian/ubuntu
        dnf install sane-backends   # fedora
    """

    name = "sane"

    def __init__(self):
        if sys.platform != "linux":  # pragma: no cover
            raise RuntimeError("SANE provider is only available on Linux")

    @staticmethod
    def _sane():
        try:
            import sane

            return sane
        except ImportError as exc:  # pragma: no cover
            raise RuntimeError(
                "python-sane is not installed. Run: pip install python-sane"
            ) from exc

    def list_sources(self) -> List[str]:
        sane = self._sane()
        sane.init()
        try:
            return [dev[0] for dev in sane.get_devices()]
        finally:
            sane.exit()

    def scan(self, options: ScanOptions) -> List[Image.Image]:
        sane = self._sane()
        sane.init()
        images: List[Image.Image] = []
        try:
            devices = sane.get_devices()
            if not devices:
                raise ScanError("No SANE devices found")
            names = [options.source] if options.source else [devices[0][0]]
            mode = {
                "color": "color",
                "grayscale": "gray",
                "bw": "lineart",
            }.get((options.color_mode or "color").lower(), "color")
            for _ in range(max(1, options.pages)):
                for name in names:
                    dev = sane.open(name)
                    try:
                        dev.resolution = int(options.resolution)
                        dev.mode = mode
                        dev.start()
                        images.append(dev.snap())
                    finally:
                        dev.close()
        finally:
            sane.exit()
        return images


class WiaProvider(BaseProvider):
    """Windows Image Acquisition (WIA) via the WIA scripting COM object.

    Uses the scanner's WIA driver (which most consumer MFPs such as the Brother
    DCP series ship with) instead of TWAIN. Requires the `comtypes` package and
    a Python build whose bitness matches the registered WIA driver.

    The capture is fully automated (no vendor dialog): we request the device's
    transfer item, apply DPI / colour mode and issue a direct PNG transfer.
    """

    name = "wia"

    # WIA_ERROR_DEVICE_BUSY (0x80041806): returned on the first capture after
    # the scanner wakes up or is replugged while the driver is still settling.
    WIA_ERROR_DEVICE_BUSY = -2145320954

    # WIA.DeviceManager is only present on Windows.
    def __init__(self):
        if sys.platform != "win32":  # pragma: no cover
            raise RuntimeError("WIA provider is only available on Windows")

    @staticmethod
    def _busy_error(exc: Exception) -> bool:
        if getattr(exc, "hresult", None) == WiaProvider.WIA_ERROR_DEVICE_BUSY:
            return True
        return "busy" in str(exc).lower()

    @staticmethod
    def _comtypes():
        try:
            import comtypes.client
            return comtypes.client
        except ImportError as exc:  # pragma: no cover
            raise RuntimeError(
                "comtypes is not installed. Run: pip install comtypes"
            ) from exc

    @staticmethod
    @contextmanager
    def _wia_com():
        """COM must be initialised on the calling thread before WIA calls.

        FastAPI/uvicorn run the scan endpoints on a thread pool whose threads
        never call CoInitializeEx, so every WIA call from them fails with
        "CoInitialize has not been called" (-2147221008) without this. COM init
        is idempotent per thread: re-initialising a compatible apartment
        returns S_FALSE.

        We use ctypes rather than comtypes.CoInitializeEx() because the latter
        ignores the HRESULT: if the thread is already living in a different
        apartment it returns RPC_E_CHANGED_MODE, and we must NOT call
        CoUninitialize then or we tear down a foreign apartment and the next
        COM call on that thread fails again.
        """
        import ctypes

        ole32 = ctypes.windll.ole32
        # COINIT_APARTMENTTHREADED = 0x2. Returns S_OK (0) if we just created
        # the apartment, S_FALSE (1) if one already existed, or
        # RPC_E_CHANGED_MODE (0x80010106) if it existed in a different model.
        hr = ole32.CoInitializeEx(None, 0x2)
        own_apartment = hr in (0x0, 0x1)
        try:
            yield
        finally:
            if own_apartment:
                ole32.CoUninitialize()

    @staticmethod
    def _variant_bytes(value) -> bytes:
        # WIA ImageFile.FileData exposes bytes via .BinaryData; wrap the a
        # C array to obtain them portably.
        return bytes(value)

    def _list_device_infos(self):
        client = self._comtypes()
        manager = client.CreateObject("WIA.DeviceManager")
        infos = manager.DeviceInfos
        devices = []
        for i in range(1, infos.Count + 1):
            info = infos(i)
            devices.append(info)
        return devices

    def _connect_first(self):
        infos = self._list_device_infos()
        if not infos:
            raise ScanError("No WIA scanner devices found")
        for info in infos:
            device = info.Connect()
            if hasattr(device, "Items") and getattr(device.Items, "Count", 0) > 0:
                return device
        raise ScanError("No WIA device exposed any scanning items")

    def list_sources(self) -> List[str]:
        with self._wia_com():
            names = []
            for info in self._list_device_infos():
                try:
                    names.append(str(info.Properties("Name").Value))
                except Exception:  # pragma: no cover
                    continue
            return names

    @staticmethod
    def _apply_settings(item, options: ScanOptions):
        props = item.Properties
        try:
            props("CurrentIntent").Value = {
                "color": 1,      # WIA_INTENT_COLOR
                "grayscale": 2,  # WIA_INTENT_GRAYSCALE
                "bw": 4,         # WIA_INTENT_TEXT
            }.get((options.color_mode or "color").lower(), 1)
        except Exception:  # pragma: no cover - driver rejected, keep default
            pass
        try:
            props("HorizontalResolution").Value = int(options.resolution)
            props("VerticalResolution").Value = int(options.resolution)
        except Exception:  # pragma: no cover - driver rejected DPI, keep default
            pass

    def scan(self, options: ScanOptions) -> List[Image.Image]:
        last_error: Exception | None = None
        for attempt in range(1, 4):
            with self._wia_com():
                device = None
                try:
                    device = self._connect_first()
                    images: List[Image.Image] = []
                    for _ in range(max(1, options.pages)):
                        item = device.Items(1)
                        self._apply_settings(item, options)
                        image_file = item.Transfer(WIA_FMT_PNG)
                        raw = self._variant_bytes(image_file.FileData.BinaryData)
                        from io import BytesIO

                        images.append(Image.open(BytesIO(raw)).convert("RGB"))
                    return images
                except Exception as exc:
                    last_error = exc
                    if device is not None:
                        try:
                            device.Close()
                        except Exception:  # pragma: no cover
                            pass
                    if attempt < 3 and self._busy_error(exc):
                        time.sleep(1.5 * attempt)  # give the driver time to settle
                        continue
                    raise
        raise last_error  # pragma: no cover - unreachable


class MockProvider(BaseProvider):
    """Synthetic scanner so the agent can be developed/tested without hardware."""

    name = "mock"

    def list_sources(self) -> List[str]:
        return ["MockScanner"]

    def scan(self, options: ScanOptions) -> List[Image.Image]:
        images: List[Image.Image] = []
        for page in range(max(1, options.pages)):
            images.append(self._fake_page(page, options))
        return images

    def _fake_page(self, page: int, options: ScanOptions) -> Image.Image:
        dpi = max(72, int(options.resolution))
        width, height = int(8.5 * dpi / 72 * 4), int(11 * dpi / 72 * 4)
        img = Image.new("L", (width, height), 245)
        draw = ImageDraw.Draw(img)
        line_gap = height // 24
        for i in range(1, 24):
            y = i * line_gap
            draw.line([(0, y), (width, y)], fill=80 + (i * 6) % 120, width=width // 600)
        for x in range(0, width, max(4, width // 160)):
            draw.line([(x, 0), (x + width // 40, height)], fill=120, width=2)
        if options.color_mode.lower() == "color":
            tinted = Image.new("RGB", (width, height), (200, 210, 235))
            tinted.paste(img, (0, 0))
            img = tinted
        elif options.color_mode.lower() == "grayscale":
            img = img.convert("L")
        else:
            img = img.point(lambda p: 255 if p > 128 else 0).convert("1")
        return img


def build_provider(driver: str, fallback_to_mock: bool = True) -> BaseProvider:
    """Instantiates the requested driver, with graceful degradation to mock."""
    if driver == "folder":
        return FolderProvider()
    if driver == "scanimage" or (driver == "auto" and sys.platform == "darwin"):
        return ScanImageProvider()
    if driver == "mock":
        return MockProvider()
    if driver not in {"auto", "twain", "wia", "sane"}:
        raise ScanError("Unsupported SCANNER_DRIVER")
    if driver in ("auto", "twain"):
        try:
            if driver == "twain" or sys.platform == "win32":
                return TwainProvider()
        except Exception:
            if not fallback_to_mock:
                raise
    if driver in ("auto", "wia"):
        try:
            if driver == "wia" or sys.platform == "win32":
                return WiaProvider()
        except Exception:
            if not fallback_to_mock:
                raise
    if driver in ("auto", "sane"):
        try:
            if driver == "sane" or sys.platform.startswith("linux"):
                return SaneProvider()
        except Exception:
            if not fallback_to_mock:
                raise
    if fallback_to_mock:
        return MockProvider()
    raise ScanError("No supported scanner driver. Use SCANNER_DRIVER=folder for vendor-software button scans.")