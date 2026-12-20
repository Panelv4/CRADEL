"""Simulation doubles for offline smoke (device CLI `smoke` subcommand).

SIMULATED DEVICE + SIMULATED MODEL — results from runs using this module are
labelled "simulated" and are NEVER physical-device evidence. Physical runs
require a real device per docs/DEVICE_EVAL.md.
"""
from __future__ import annotations

import struct
import zlib
from pathlib import Path


def make_png(width: int = 8, height: int = 8, pad: int = 2048) -> bytes:
    def chunk(tag: bytes, data: bytes) -> bytes:
        c = tag + data
        return struct.pack(">I", len(data)) + c + struct.pack(">I", zlib.crc32(c) & 0xffffffff)
    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    raw = b"".join(b"\x00" + b"\x80\x80\x80" * width for _ in range(height))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(raw))
            + chunk(b"IEND", b"") + b"\x00" * pad)


DUMP_XML = ('<?xml version="1.0" encoding="UTF-8"?>\n<hierarchy>'
            '<node text="Settings" class="android.widget.TextView" clickable="false" bounds="[0,0][100,50]"/>'
            '<node text="Network &amp; internet" class="android.widget.Button" clickable="true" bounds="[0,60][800,140]"/>'
            '<node text="Display" class="android.widget.Button" clickable="true" bounds="[0,150][800,230]"/>'
            '</hierarchy>')


class FakeAdbRunner:
    """Simulates the adb binary at the process boundary (for smoke/tests only)."""

    def __init__(self):
        self.connected = True
        self.screencap_ok = True
        self.dump_xml = DUMP_XML
        self.focus = "mCurrentFocus=Window{123 u0 com.android.settings/com.android.settings.MainActivity}"
        self.calls: list[list[str]] = []

    def __call__(self, cmd: list[str], timeout: float = 20.0):
        self.calls.append(cmd)
        if cmd[1:2] == ["-s"]:
            cmd = [cmd[0]] + cmd[3:]
        if cmd[1:2] == ["devices"]:
            state = "device" if self.connected else "offline"
            return 0, f"List of devices attached\nSIM123\t{state} product:pad model:RealmePad2 device:pad\n", ""
        if "get-state" in cmd:
            return (0, "device\n", "") if self.connected else (1, "", "offline")
        if "getprop" in cmd:
            props = {"ro.product.model": "Realme Pad 2 (SIMULATED)", "ro.product.manufacturer": "realme",
                     "ro.build.version.release": "14", "ro.build.version.sdk": "34",
                     "ro.product.device": "pad", "ro.build.display.id": "SIM"}
            return 0, props.get(cmd[-1], "") + "\n", ""
        if cmd[1:3] == ["shell", "wm"] and "size" in cmd:
            return 0, "Physical size: 2000x1200\n", ""
        if cmd[1:3] == ["shell", "wm"] and "density" in cmd:
            return 0, "Physical density: 320\n", ""
        if "screencap" in cmd:
            return (0, "", "") if self.screencap_ok else (1, "", "secure window")
        if "pull" in cmd:
            Path(cmd[-1]).write_bytes(make_png())
            return 0, "1 file pulled", ""
        if "uiautomator" in cmd and "dump" in cmd:
            return 0, "UI hierarchy dumped", ""
        if "cat" in cmd:
            return 0, self.dump_xml, ""
        if "dumpsys" in cmd:
            return 0, self.focus, ""
        return 0, "", ""
