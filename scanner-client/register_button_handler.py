"""DEPRECATED - do not use.

This Still Image (STI) registry handler was replaced by the ControlCenter4
folder watcher (cc4_watcher.py). System testing confirmed the Brother DCP-1510
driver processes the physical Start button internally via ControlCenter4 and
does NOT dispatch Windows STI events, so the Cmdline handler registered here is
never launched. Kept only for reference / rollback. Prefer cc4_watcher.py.

-------------------------------------------------------------------------------
(Original docstring preserved below.)
-------------------------------------------------------------------------------
Register / unregister this scanner agent as the handler for the scanner's
physical "Scan" buttons.

The Brother DCP-1510 exposes per-device still-image events (ScanToFile,
ScanToEmail, ScanToOcr, ScanToSpApp) under the WIA/STI device class key:

    HKLM\\SYSTEM\\CurrentControlSet\\Control\\Class\\{6BDD1FC6-...}\\<instance>\\Events\\
        ScanToFile
            GUID = {fc4767c1-...}      (the scan-to-file button event)
            LaunchApplications = *
            DefaultHandler = <guid>    <- what to run when the button is pressed
            \\<guid>
                Name     = EDI Scan Agent
                Desc     = EDI Scan Agent
                Icon     = sti.dll,0
                Cmdline  = "<trigger>" %1 %2

Press the "Scan" button on the device and the still-image event monitor launches
the Cmdline instead of Windows Fax and Scan. The trigger (trigger_button.pyw)
then POSTs to POST /scan/button on the running agent.

Run as Administrator:
    register_button_handler.py [--unregister] [--dry-run] [--device <name>]
"""

from __future__ import annotations

import argparse
import subprocess
import sys
import uuid
import winreg
from pathlib import Path

WIA_CLASS = r"SYSTEM\CurrentControlSet\Control\Class\{6BDD1FC6-810F-11D0-BEC7-08002BE2092F}"
# Key under which each event stores its runnable handler.
HANDLER_NAME = "EDI Scan Agent"

# Scanner-device still-image events and their friendly labels (Brother DCP WIA).
EVENTS = {
    "ScanToFile": "Scan To File - Button Press",
    "ScanToEmail": "Scan To E-mail - Button Press",
    "ScanToOcr": "Scan To OCR - Button Press",
    "ScanToSpApp": "Scan To Image - Button Press",
}

BACKUP_PATH = Path(__file__).resolve().parent / "scanner-events-backup.reg"
GLOBAL_BACKUP_PATH = Path(__file__).resolve().parent / "stillimage-events-backup.reg"

KEY_WOW64_64KEY = 0x0100
KEY_ALL_ACCESS = 0xF003F

# Machine-wide still-image button events the STI service actually consults when a
# physical button is pressed. Per-device "Events" keys (EVENTS above) are NOT
# honoured for the button, which is why Windows Fax and Scan (wfs.exe) kept
# winning despite the per-device DefaultHandler being set.
STILL_IMAGE = r"SYSTEM\CurrentControlSet\Control\StillImage"
GLOBAL_EVENTS = {
    "ScanButton": "Scan To Image - Button Press",  # {A6C5A715-...} == ScanToSpApp
    "EmailImage": "Scan To E-mail - Button Press",  # {C686DCEE-...} == ScanToEmail
    "PrintImage": "Print To Image - Button Press",
    "FaxImage": "Fax To Image - Button Press",
}

# Our handler registered as a proper CLSID (LocalServer32) - the same shape the
# shipping wiaacmgr.exe handler uses, which the STI service demonstrably honours.
HANDLER_GUID = "{" + str(uuid.uuid5(uuid.NAMESPACE_URL, "edi-scan-agent-handler")).upper() + "}"


def _open_class(access):
    return winreg.OpenKey(
        winreg.HKEY_LOCAL_MACHINE,
        WIA_CLASS,
        0,
        access | KEY_WOW64_64KEY,
    )


def find_device_instance(substring: str | None):
    """Return (index, friendlyName) of a scanner instance. Prefers an exact
    friendly-name substring match, else the first image/scanner device."""
    matches = []
    with _open_class(winreg.KEY_READ) as key:
        i = 0
        while True:
            try:
                name = winreg.EnumKey(key, i)
            except OSError:
                break
            i += 1
            if name == "Configuration" or not name.isdigit():
                continue
            try:
                inst = winreg.OpenKey(key, name, 0, winreg.KEY_READ | KEY_WOW64_64KEY)
            except OSError:
                continue
            with inst:
                friendly = _reg_value(inst, "FriendlyName") or _reg_value(inst, "DriverDesc") or ""
                dtype = _reg_value(inst, "DeviceType")
            if not friendly:
                continue
            is_scanner = str(dtype) == "1"
            if substring and substring.lower() in friendly.lower():
                return name, friendly
            if is_scanner:
                matches.append((name, friendly))
    if matches:
        return matches[0]
    return (None, None)


def _reg_value(key, name, default=""):
    try:
        value, _ = winreg.QueryValueEx(key, name)
        return value
    except OSError:
        return default


def backup_events(instance: str) -> str:
    """Export the instance's Events subtree to a .reg so the change is reversible."""
    cmd = ["reg", "export", rf"{WIA_CLASS}\{instance}", str(BACKUP_PATH), "/y"]
    subprocess.run(cmd, check=False)
    return str(BACKUP_PATH)


def write_handler(instance: str, trigger: str) -> None:
    handler_guid = "{" + str(uuid.uuid5(uuid.NAMESPACE_URL, "edi-scan-agent" + instance)).upper() + "}"
    with _open_class(winreg.KEY_ALL_ACCESS) as class_key:
        with winreg.CreateKeyEx(class_key, f"{instance}\\Events", 0, winreg.KEY_WRITE | KEY_WOW64_64KEY) as evs:
            for sub, label in EVENTS.items():
                with winreg.CreateKeyEx(evs, sub, 0, winreg.KEY_WRITE | KEY_WOW64_64KEY) as ev:
                    winreg.SetValueEx(ev, "DefaultHandler", 0, winreg.REG_SZ, handler_guid)
                with winreg.CreateKeyEx(evs, f"{sub}\\{handler_guid}", 0, winreg.KEY_WRITE | KEY_WOW64_64KEY) as h:
                    winreg.SetValueEx(h, "Name", 0, winreg.REG_SZ, HANDLER_NAME)
                    winreg.SetValueEx(h, "Desc", 0, winreg.REG_SZ, label)
                    winreg.SetValueEx(h, "Icon", 0, winreg.REG_SZ, "sti.dll,0")
                    winreg.SetValueEx(h, "Cmdline", 0, winreg.REG_SZ, f'"{trigger}" %1 %2')
    return handler_guid


def backup_global_events() -> str:
    """Export the global StillImage subtree so the change is reversible."""
    cmd = ["reg", "export", STILL_IMAGE, str(GLOBAL_BACKUP_PATH), "/y"]
    subprocess.run(cmd, check=False)
    return str(GLOBAL_BACKUP_PATH)


def _trigger_cmdline(pythonw: str, trigger: str) -> str:
    """Command STI runs for our handler subkey (mirrors wfs.exe's Cmdline entry).

    STI appends the event id + device id after the command, so trigger_button.pyw
    receives them as argv. wfs.exe fails as a bare CLSID LocalServer32 because STI
    handlers must implement IStiUSD/IStiDeviceControl, but a Cmdline-style subkey
    (exactly how wfs.exe is wired on the global ScanButton event) is honoured.
    """
    return f'"{pythonw}" "{trigger}" %1 %2'


def write_global_handler(pythonw: str, trigger: str) -> None:
    """Add a Cmdline-style handler subkey and set it as DefaultHandler on the
    global still-image button events - the same shape as the working wfs.exe entry
    on ScanButton, but pointing at our trigger."""
    with winreg.CreateKeyEx(
        winreg.HKEY_LOCAL_MACHINE, STILL_IMAGE + r"\Events", 0, winreg.KEY_WRITE | KEY_WOW64_64KEY
    ) as events:
        for sub, label in GLOBAL_EVENTS.items():
            try:
                ev = winreg.OpenKey(events, sub, 0, winreg.KEY_WRITE | KEY_WOW64_64KEY)
            except OSError:
                continue
            with ev:
                winreg.SetValueEx(ev, "DefaultHandler", 0, winreg.REG_SZ, HANDLER_GUID)
                winreg.SetValueEx(ev, "LaunchApplications", 0, winreg.REG_SZ, "*")
                # Recreate the handler subkey so the Cmdline always reflects the
                # current pythonw/trigger paths (os an old stale one is present).
                try:
                    winreg.DeleteKey(ev, HANDLER_GUID)
                except OSError:
                    pass
                with winreg.CreateKeyEx(ev, HANDLER_GUID, 0, winreg.KEY_WRITE | KEY_WOW64_64KEY) as h:
                    winreg.SetValueEx(h, "Name", 0, winreg.REG_SZ, HANDLER_NAME)
                    winreg.SetValueEx(h, "Desc", 0, winreg.REG_SZ, label)
                    winreg.SetValueEx(h, "Icon", 0, winreg.REG_SZ, "sti.dll,0")
                    winreg.SetValueEx(h, "Cmdline", 0, winreg.REG_SZ, _trigger_cmdline(pythonw, trigger))


def clear_global_handler() -> None:
    """Remove our handler subkey + DefaultHandler from the global still-image events."""
    clsid_key = rf"Software\Classes\CLSID\{HANDLER_GUID}"
    try:
        winreg.DeleteKey(winreg.HKEY_LOCAL_MACHINE, clsid_key + r"\LocalServer32")
    except OSError:
        pass
    try:
        winreg.DeleteKey(winreg.HKEY_LOCAL_MACHINE, clsid_key)
    except OSError:
        pass
    try:
        with winreg.OpenKey(
            winreg.HKEY_LOCAL_MACHINE,
            STILL_IMAGE + r"\Events",
            0,
            winreg.KEY_ALL_ACCESS | KEY_WOW64_64KEY,
        ) as events:
            for sub in GLOBAL_EVENTS:
                try:
                    ev = winreg.OpenKey(events, sub, 0, winreg.KEY_ALL_ACCESS | KEY_WOW64_64KEY)
                except OSError:
                    continue
                with ev:
                    try:
                        winreg.DeleteKey(ev, HANDLER_GUID)
                    except OSError:
                        pass
                    if _reg_value(ev, "DefaultHandler") == HANDLER_GUID:
                        try:
                            winreg.DeleteValue(ev, "DefaultHandler")
                        except OSError:
                            pass
    except OSError:
        pass


def clear_handler(instance: str) -> None:
    with _open_class(winreg.KEY_ALL_ACCESS) as class_key:
        try:
            evs = winreg.OpenKey(class_key, f"{instance}\\Events", 0, winreg.KEY_READ | KEY_WOW64_64KEY)
        except OSError:
            return
        for sub in EVENTS:
            try:
                ev = winreg.OpenKey(evs, sub, 0, winreg.KEY_ALL_ACCESS | KEY_WOW64_64KEY)
            except OSError:
                continue
            with ev:
                # Remove the GUID handler subkeys we added.
                j = 0
                while True:
                    try:
                        child = winreg.EnumKey(ev, j)
                    except OSError:
                        break
                    try:
                        with winreg.OpenKey(ev, child, 0, winreg.KEY_READ | KEY_WOW64_64KEY) as ck:
                            name = _reg_value(ck, "Name")
                    except OSError:
                        j += 1
                        continue
                    if name == HANDLER_NAME:
                        winreg.DeleteKey(ev, child)
                    else:
                        j += 1
                try:
                    winreg.DeleteValue(ev, "DefaultHandler")
                except OSError:
                    pass


def main() -> int:
    ap = argparse.ArgumentParser(description="Bind the scanner Scan buttons to the scan agent.")
    ap.add_argument("--unregister", action="store_true", help="remove the handler binding")
    ap.add_argument("--dry-run", action="store_true", help="print what would be done, change nothing")
    ap.add_argument("--device", default=None, help="substring of the scanner friendly name")
    args = ap.parse_args()

    instance, friendly = find_device_instance(args.device)
    if instance is None:
        print("No scanner device instance found under", WIA_CLASS)
        return 2

    trigger = str(Path(__file__).resolve().parent / "trigger_button.pyw")
    print(f"Device instance: {instance} ({friendly})")
    print(f"Trigger:        {trigger}")
    print(f"BACKUP PATH:    {BACKUP_PATH}")

    # Find pythonw.exe (no console window - good for an STI-launched process).
    pythonw = _find_pythonw()
    if pythonw is None:
        print("ERROR: could not locate pythonw.exe to register the handler Cmdline")
        return 2
    print(f"pythonw:        {pythonw}")

    if args.dry_run:
        print(
            f"[dry-run] would {'register' if not args.unregister else 'unregister'}"
            f" global handler '{HANDLER_NAME}' ({HANDLER_GUID}) for {list(GLOBAL_EVENTS)}"
        )
        return 0

    if not args.unregister:
        backup = backup_global_events()
        print(f"Backed up global StillImage events -> {backup}")
        write_global_handler(pythonw, trigger)
        print(f"Set {HANDLER_NAME} ({HANDLER_GUID}) as DefaultHandler for {list(GLOBAL_EVENTS)}")
        print(f"Cmdline: {_trigger_cmdline(pythonw, trigger)}")
        print("Press the scanner's Scan button to capture; it will now POST to the agent.")
    else:
        clear_global_handler()
        clear_handler(instance)
        print("Removed handler CLSID + DefaultHandler binding.")
    return 0


def _find_pythonw():
    """Return an absolute pythonw.exe path, preferring a console-free host for
    the STI-launched trigger. Checks the running interpreter's own directory
    first (works inside .venv32 / .venv), then shims/python launcher."""
    candidates = [
        str(Path(sys.executable).with_name("pythonw.exe")),
    ]
    # <interpreter dir>\Scripts\pythonw.exe (venv)
    scripts = Path(sys.executable).parent / "Scripts"
    if scripts.joinpath("pythonw.exe").exists():
        candidates.append(str(scripts / "pythonw.exe"))
    for c in candidates:
        if Path(c).exists():
            return c
    return None


if __name__ == "__main__":
    sys.exit(main())
