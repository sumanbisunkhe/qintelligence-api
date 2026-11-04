"""Probe: does the Brother DCP-1510 physical Start button emit a native WIA event?

Subscribes an in-process IWiaEventCallback to the native WIA Device Manager (2)
and logs every ImageEvent for ~25 seconds while the operator presses Start.
This bypasses the STI event monitor entirely and talks to the WIA driver
directly, so it tells us whether the button ever surfaces as a WIA event.

Run with 32-bit Python (matching the WIA driver):
    .venv32\\Scripts\\python.exe wia_event_probe.py

Diagnostic harness only - not part of the scan agent.
"""

from __future__ import annotations

import ctypes
import ctypes.wintypes as wt
import sys
import time
from ctypes import POINTER, byref, c_long, c_void_p, cast

import comtypes
import comtypes.client

# ------------------------------------------------------------------ CLSIDs / IIDs
CLSID_WiaDevMgr2 = comtypes.GUID("{B6C292BC-7C88-41EE-8B54-8EC92617E599}")
IID_IWiaDevMgr2 = comtypes.GUID("{79C07CF1-CBDD-41EE-8EC3-F00080CAA20B}")
CLSID_WiaDevMgr = comtypes.GUID("{A1F4E726-8CF1-11D1-BF92-0060081ED811}")
IID_IWiaDevMgr = comtypes.GUID("{A1F4E726-8CF1-11D1-BF92-0060081ED811}")

# ------------------------------------------------------------------ even GUIDs
WIA_EVENTS = {
    "{A6C5A715-8C6E-11D2-977A-0000F87A926F}": "Scan Image",
    "{FC4767C1-C8B3-48A2-9CFA-2E90CB3D3590}": "Scan Image2/File",
    "{C686DCEE-54F2-419E-9A27-2FC7F2E98F9E}": "Scan Email",
    "{9D095B89-37D6-4877-AFED-62A297DC6DBE}": "Scan OCR",
    "{C00EB793-8C6E-11D2-977A-0000F87A926F}": "Scan Fax",
    "{9B2B662C-6185-438C-B68B-E39EE25E6CB5}": "Scan Film",
    "{B441F425-8C6E-11D2-977A-0000F87A926F}": "Scan Print",
}

# ---------------------------------------------------------------- IWiaEventCallback
EventCallback_iid = comtypes.GUID("{A5DCBF10-6530-11D2-9B1A-0000F87571DA}")


class IWiaEventCallback(comtypes.IUnknown):
    _iid_ = EventCallback_iid
    _methods_ = [
        comtypes.COMMETHOD(
            [], ctypes.c_long,
            "ImageEvent",
            (["in"], ctypes.POINTER(comtypes.GUID), "pEventGUID"),
            (["in"], ctypes.c_wchar_p, "bstrEventDescription"),
            (["in"], ctypes.c_wchar_p, "bstrDeviceID"),
            (["in"], ctypes.c_wchar_p, "bstrItemID"),
            (["in"], c_long, "lItemType"),
            (["in"], c_long, "lReserved"),
            (["in"], ctypes.POINTER(comtypes.IUnknown), "pEventData"),
        )
    ]

    def ImageEvent(self, pEventGUID, bstrEventDescription, bstrDeviceID, bstrItemID, lItemType, lReserved, pEventData):
        guid = str(pEventGUID.contents)
        name = WIA_EVENTS.get(guid.upper(), "?")
        print(
            f">> WIA EVENT {name} guid={guid} desc={bstrEventDescription!r} "
            f"device={bstrDeviceID!r} item={bstrItemID!r} type={lItemType}",
            flush=True,
        )
        return 0


# ---------------------------------------------------------------- IWiaDevMgr (v1) / IWiaDevMgr2
# Native WIA device-manager vtable. The stisvc-hosted object exposes IWiaDevMgr
# (v1, IID == CLSID {A1F4E726...}). RegisterEventCallbackInterface is at slot 6
# for v1 (slot 5 for v2). Signature per wia.h:
#   RegisterEventCallbackInterface(lFlags, bstrDeviceID, bstrEventID,
#                                  pIWiaEventCallback, &pEventObject)
class IWiaDevMgr(comtypes.IUnknown):
    _iid_ = IID_IWiaDevMgr
    _methods_ = [
        comtypes.COMMETHOD([], ctypes.c_long, "EnumDeviceInfo",
                           (["in"], c_long, "lFlag"), (["out"], ctypes.POINTER(c_void_p), "ppIEnum")),
        comtypes.COMMETHOD([], ctypes.c_long, "CreateDevice",
                           (["in"], ctypes.c_wchar_p, "bstrDeviceID"),
                           (["out"], ctypes.POINTER(c_void_p), "ppItem")),
        comtypes.COMMETHOD([], ctypes.c_long, "SelectDeviceDlg",
                           (["in"], wt.HWND, "hwndParent"), (["in"], c_long, "lDeviceType"),
                           (["in"], c_long, "lFlags"), (["out"], POINTER(ctypes.c_wchar_p), "pbstrDeviceID"),
                           (["out"], ctypes.POINTER(c_void_p), "ppItemRoot")),
        comtypes.COMMETHOD([], ctypes.c_long, "SelectDeviceDlgID",
                           (["in"], wt.HWND, "hwndParent"), (["in"], c_long, "lDeviceType"),
                           (["in"], c_long, "lFlags"), (["out"], POINTER(ctypes.c_wchar_p), "pbstrDeviceID")),
        comtypes.COMMETHOD([], ctypes.c_long, "GetImageDlg",
                           (["in"], wt.HWND, "hwndParent"), (["in"], c_long, "lDeviceType"),
                           (["in"], c_long, "lFlags"), (["in"], c_long, "lIntent"),
                           (["in"], c_void_p, "pItemRoot"), (["in"], POINTER(ctypes.c_wchar_p), "pbstrFilename"),
                           (["in"], POINTER(comtypes.GUID), "pguidFormat")),
        comtypes.COMMETHOD([], ctypes.c_long, "RegisterEventCallbackProgram",
                           (["in"], c_long, "lFlags"), (["in"], ctypes.c_wchar_p, "bstrDeviceID"),
                           (["in"], ctypes.c_wchar_p, "bstrEventID"), (["in"], ctypes.c_wchar_p, "bstrCommandline"),
                           (["in"], ctypes.c_wchar_p, "bstrName"), (["in"], ctypes.c_wchar_p, "bstrDescription"),
                           (["in"], ctypes.c_wchar_p, "bstrIcon")),
        comtypes.COMMETHOD([], ctypes.c_long, "RegisterEventCallbackInterface",
                           (["in"], c_long, "lFlags"), (["in"], ctypes.c_wchar_p, "bstrDeviceID"),
                           (["in"], ctypes.c_wchar_p, "bstrEventID"),
                           (["in"], POINTER(IWiaEventCallback), "pIWiaEventCallback"),
                           (["out"], POINTER(POINTER(IWiaEventCallback)), "pEventObject")),
        comtypes.COMMETHOD([], ctypes.c_long, "RegisterEventCallbackCLSID",
                           (["in"], c_long, "lFlags"), (["in"], ctypes.c_wchar_p, "bstrDeviceID"),
                           (["in"], ctypes.c_wchar_p, "bstrEventID"), (["in"], comtypes.GUID, "clsidHandler"),
                           (["in"], c_long, "lFlags2")),
    ]


class IWiaDevMgr2(comtypes.IUnknown):
    _iid_ = IID_IWiaDevMgr2
    _methods_ = [
        comtypes.COMMETHOD([], ctypes.c_long, "EnumDeviceInfo",
                           (["in"], c_long, "lFlag"), (["out"], ctypes.POINTER(c_void_p), "ppIEnum")),
        comtypes.COMMETHOD([], ctypes.c_long, "CreateDevice",
                           (["in"], c_long, "lFlags"), (["in"], ctypes.c_wchar_p, "bstrDeviceID"),
                           (["out"], ctypes.POINTER(c_void_p), "ppItem")),
        comtypes.COMMETHOD([], ctypes.c_long, "SelectDeviceDlg",
                           (["in"], wt.HWND, "hwndParent"), (["in"], c_long, "lDeviceType"),
                           (["in"], c_long, "lFlags"), (["out"], POINTER(ctypes.c_wchar_p), "pbstrDeviceID"),
                           (["out"], ctypes.POINTER(c_void_p), "ppItemRoot")),
        comtypes.COMMETHOD([], ctypes.c_long, "SelectDeviceDlgID",
                           (["in"], wt.HWND, "hwndParent"), (["in"], c_long, "lDeviceType"),
                           (["in"], c_long, "lFlags"), (["out"], POINTER(ctypes.c_wchar_p), "pbstrDeviceID")),
        comtypes.COMMETHOD([], ctypes.c_long, "RegisterEventCallbackProgram",
                           (["in"], c_long, "lFlags"), (["in"], ctypes.c_wchar_p, "bstrDeviceID"),
                           (["in"], ctypes.c_wchar_p, "bstrEventID"), (["in"], ctypes.c_wchar_p, "bstrCommandline"),
                           (["in"], ctypes.c_wchar_p, "bstrName"), (["in"], ctypes.c_wchar_p, "bstrDescription"),
                           (["in"], ctypes.c_wchar_p, "bstrIcon")),
        comtypes.COMMETHOD([], ctypes.c_long, "RegisterEventCallbackInterface",
                           (["in"], c_long, "lFlags"), (["in"], ctypes.c_wchar_p, "bstrDeviceID"),
                           (["in"], ctypes.c_wchar_p, "bstrEventID"),
                           (["in"], POINTER(IWiaEventCallback), "pIWiaEventCallback"),
                           (["out"], POINTER(POINTER(IWiaEventCallback)), "pEventObject")),
        comtypes.COMMETHOD([], ctypes.c_long, "RegisterEventCallbackCLSID",
                           (["in"], c_long, "lFlags"), (["in"], ctypes.c_wchar_p, "bstrDeviceID"),
                           (["in"], ctypes.c_wchar_p, "bstrEventID"), (["in"], comtypes.GUID, "clsidHandler"),
                           (["in"], c_long, "lFlags2")),
    ]


def pump(duration: float) -> None:
    """Pump COM messages so WIA can deliver events asynchronously."""
    from ctypes import windll

    user32 = windll.user32
    ole32 = windll.ole32
    deadline = time.time() + duration
    while time.time() < deadline:
        msg = wt.MSG()
        # MsgWaitForMultipleObjects with QS_ALLINPUT to block until a message or timeout.
        ret = user32.MsgWaitForMultipleObjects(0, None, False, 200, 0xFF)
        while user32.PeekMessageW(byref(msg), None, 0, 0, 0x0001):
            user32.TranslateMessage(byref(msg))
            user32.DispatchMessageW(byref(msg))


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    print("WIA event probe starting...", flush=True)
    comtypes.CoInitialize()

    # First confirm the object activates at all (as IUnknown).
    try:
        unk = comtypes.CoCreateInstance(CLSID_WiaDevMgr)
        print(f"WIA DevMgr activated. default iface type={type(unk).__name__} iid={getattr(type(unk),'_iid_',None)}", flush=True)
    except Exception as exc:
        print(f"Could not activate CLSID_WiaDevMgr: {exc}", flush=True)
        return 2

    # Probe which interfaces the object exposes.
    IID_IDispatch = comtypes.GUID("{00020400-0000-0000-C000-000000000046}")
    IID_IDeviceManager = comtypes.GUID("{73856D9A-2720-487A-A584-21D5774E9D0F}")
    devmgr = None
    for target, label in (
        (IID_IDispatch, "IDispatch"),
        (IID_IDeviceManager, "IDeviceManager(automation)"),
        (IWiaDevMgr, "IWiaDevMgr(v1)"),
        (IWiaDevMgr2, "IWiaDevMgr2"),
    ):
        try:
            if isinstance(target, type) and issubclass(target, comtypes.IUnknown):
                q = unk.QueryInterface(target)
            else:
                q = unk.QueryInterface(target if isinstance(target, comtypes.GUID) else comtypes.GUID(target))
            print(f"  exposes {label} ({getattr(target,'_iid_',target)})", flush=True)
            if label in ("IWiaDevMgr(v1)", "IWiaDevMgr2"):
                devmgr = q
                label_actual = label
        except Exception as exc:
            print(f"  no {label}: {exc}", flush=True)
    if devmgr is None:
        print("Could not QI any native WIA interface.", flush=True)
        return 2
    if devmgr is None:
        print("Could not create native WIA Device Manager.", flush=True)
        return 2
    print(f"Created {label_actual}: {devmgr}", flush=True)

    callback = IWiaEventCallback()
    print("Subscribing event callbacks with empty DeviceID (all devices)...", flush=True)
    for guid, name in WIA_EVENTS.items():
        try:
            evt = POINTER(IWiaEventCallback)()
            hr = devmgr.RegisterEventCallbackInterface(0, "", guid, callback, byref(evt))
            print(f"  {name} ({guid}) -> hr=0x{hr & 0xFFFFFFFF:08X}", flush=True)
        except Exception as exc:
            print(f"  register {name} failed: {exc}", flush=True)

    print("-" * 60, flush=True)
    print("Probing for 25s. Press the scanner's physical Start button now.", flush=True)
    pump(float(sys.argv[1]) if len(sys.argv) > 1 else 25)
    print("-" * 60, flush=True)
    print("Done. If no WO WIA EVENT lines appeared, the firmware does not emit "
          "a WIA event for this button.", flush=True)
    comtypes.CoUninitialize()
    return 0


if __name__ == "__main__":
    sys.exit(main())

