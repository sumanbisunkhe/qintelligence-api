"""Enumerate which scan-button events THIS Brother scanner's driver declares.

Uses the WIA automation model (the same one the agent scans with) to list the
device's DeviceEvents. If the driver does not declare a reusable scan event for
the physical Start button, no in-process WIA listener can receive it.

Run with 32-bit Python:  .venv32\\Scripts\\python.exe wia_events_enum.py
"""

from __future__ import annotations

import sys

import comtypes.client


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    comtypes.client.GetModule(r"C:\Windows\SysWOW64\wiaaut.dll")
    from comtypes.client import CreateObject

    import comtypes.gen.WIA as W

    mgr = CreateObject("WIA.DeviceManager")
    print("DeviceManager device count:", mgr.DeviceInfos.Count, flush=True)

    for i in range(1, mgr.DeviceInfos.Count + 1):
        info = mgr.DeviceInfos(i)
        try:
            name = str(info.Properties("Name").Value)
        except Exception:
            name = "<unknown>"
        typeid = 0
        try:
            typeid = int(info.Type)
        except Exception:
            pass
        print("\n=== DeviceInfo", i, "name =", name, "type =", typeid, flush=True)
        # List properties quickly
        plist = []
        for pi in range(1, info.Properties.Count + 1):
            try:
                pname = info.Properties(pi).Name
            except Exception:
                continue
            plist.append(str(pname))
        print("  property names:", ", ".join(plist[:30]), flush=True)

        # Enumerate declared events
        try:
            evcount = info.Events.Count
            print("  declared Events.Count =", evcount, flush=True)
            for e in range(1, evcount + 1):
                ev = info.Events(e)
                evid = None
                evname = None
                try:
                    evid = str(ev.EventID)  # or .GUID
                except Exception:
                    try:
                        evid = str(getattr(ev, "EventID"))
                    except Exception:
                        evid = "?"
                try:
                    evname = str(ev.Name)
                except Exception:
                    evname = "?"
                print(f"    event[{e}] id={evid} name={evname}", flush=True)
        except Exception as exc:
            print("  events enumeration failed:", exc, flush=True)

        # Try connecting and list Item events.
        try:
            dev = info.Connect()
            print("  connected. Item count =", dev.Items.Count, flush=True)
        except Exception as exc:
            print("  connect failed:", exc, flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
