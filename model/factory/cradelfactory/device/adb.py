"""Android device connection layer over ADB (mission §3).

All device I/O goes through an injectable `runner` so tests mock ADB at the
process boundary. Nothing is assumed connected/authorised until verified.
"""
from __future__ import annotations

import re
import shutil
import subprocess
import time
from dataclasses import dataclass, field


class DeviceError(RuntimeError):
    pass


class DeviceDisconnected(DeviceError):
    pass


def default_runner(cmd: list[str], timeout: float = 20.0) -> tuple[int, str, str]:
    try:
        p = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)
        return p.returncode, p.stdout, p.stderr
    except FileNotFoundError as exc:
        raise DeviceError(f"adb not found on PATH — install Android platform-tools ({exc})") from exc
    except subprocess.TimeoutExpired as exc:
        raise DeviceError(f"adb timed out: {' '.join(cmd[:4])}…") from exc


@dataclass
class DeviceInfo:
    serial: str
    state: str
    model: str = ""
    android_version: str = ""
    sdk: int = 0
    resolution: str = ""
    density: str = ""
    manufacturer: str = ""
    props: dict = field(default_factory=dict)

    def to_dict(self) -> dict:
        return dict(self.__dict__)


class AdbClient:
    def __init__(self, serial: str | None = None, runner=default_runner,
                 wireless: bool = False):
        self.serial = serial
        self.runner = runner
        self.wireless = wireless        # wireless ADB only when explicitly enabled

    def _adb(self, *args: str, timeout: float = 20.0) -> tuple[int, str, str]:
        cmd = ["adb"]
        if self.serial:
            cmd += ["-s", self.serial]
        cmd += list(args)
        return self.runner(cmd, timeout=timeout)

    # ------------------------------------------------ discovery / identity
    def devices(self) -> list[dict]:
        rc, out, err = self.runner(["adb", "devices", "-l"], timeout=10.0)
        if rc != 0:
            raise DeviceError(f"adb devices failed: {err.strip()}")
        found = []
        for line in out.splitlines()[1:]:
            line = line.strip()
            if not line or line.startswith("*"):
                continue
            parts = line.split()
            serial, state = parts[0], parts[1]
            meta = dict(re.findall(r"(\S+):(\S+)", " ".join(parts[2:])))
            found.append({"serial": serial, "state": state,
                          "model": meta.get("model", ""), "product": meta.get("product", "")})
        return found

    def discover(self) -> list[dict]:
        online = [d for d in self.devices() if d["state"] == "device"]
        if self.wireless:
            return [d for d in online]           # explicit opt-in; same listing
        return [d for d in online if ":" not in d["serial"]]   # USB serials only by default

    def connect_wireless(self, host_port: str) -> str:
        if not self.wireless:
            raise DeviceError("wireless ADB disabled — pass wireless=True explicitly")
        rc, out, err = self.runner(["adb", "connect", host_port], timeout=10.0)
        return out.strip() or err.strip()

    def attach(self) -> "AdbClient":
        """Pick a device automatically (first online) and record its serial."""
        found = self.discover()
        if not found:
            raise DeviceError("no authorised Android device found — see docs/DEVICE_EVAL.md "
                              "(enable USB debugging + authorise this computer)")
        self.serial = found[0]["serial"]
        return self

    # ------------------------------------------------ health
    def state(self) -> str:
        if not self.serial:
            raise DeviceError("no device attached")
        rc, out, _ = self._adb("get-state", timeout=5.0)
        if rc != 0:
            raise DeviceDisconnected(f"device {self.serial} unreachable: {out.strip()}")
        return out.strip()

    def ensure_connected(self) -> None:
        if self.state() != "device":
            raise DeviceDisconnected(f"device {self.serial} not in 'device' state")

    def info(self) -> DeviceInfo:
        self.ensure_connected()
        def prop(name: str) -> str:
            rc, out, _ = self._adb("shell", "getprop", name, timeout=8.0)
            return out.strip() if rc == 0 else ""
        rc, out, _ = self._adb("shell", "wm", "size", timeout=8.0)
        m = re.search(r"(\d+x\d+)", out)
        rc2, out2, _ = self._adb("shell", "wm", "density", timeout=8.0)
        dm = re.search(r"(\d+)", out2)
        return DeviceInfo(
            serial=self.serial or "", state="device",
            model=prop("ro.product.model"), manufacturer=prop("ro.product.manufacturer"),
            android_version=prop("ro.build.version.release"),
            sdk=int(prop("ro.build.version.sdk") or 0),
            resolution=m.group(1) if m else "", density=dm.group(1) if dm else "",
            props={"device": prop("ro.product.device"), "build": prop("ro.build.display.id")})

    # ------------------------------------------------ capture
    def screencap(self, local_path: str) -> bool:
        """Capture the current screen to local_path. False on failure (never silent)."""
        self.ensure_connected()
        remote = "/sdcard/cradel_eval_capture.png"
        rc, _, err = self._adb("shell", "screencap", "-p", remote, timeout=15.0)
        if rc != 0:
            return False
        rc, _, err = self._adb("pull", remote, local_path, timeout=20.0)
        self._adb("shell", "rm", "-f", remote, timeout=8.0)
        return rc == 0

    def uiautomator_dump(self) -> str | None:
        """UI hierarchy XML (accessibility-node view). None on failure."""
        self.ensure_connected()
        remote = "/sdcard/cradel_window_dump.xml"
        rc, _, _ = self._adb("shell", "uiautomator", "dump", remote, timeout=15.0)
        if rc != 0:
            return None
        rc, out, _ = self._adb("shell", "cat", remote, timeout=15.0)
        self._adb("shell", "rm", "-f", remote, timeout=8.0)
        return out if rc == 0 and out.strip().startswith("<?xml") else None

    def current_package(self) -> str | None:
        rc, out, _ = self._adb("shell", "dumpsys", "window", "displays", timeout=12.0)
        m = re.search(r"mCurrentFocus=Window\{[^ ]+ [^ ]+ ([^\s/]+)/", out)
        if m:
            return m.group(1)
        rc, out, _ = self._adb("shell", "dumpsys", "activity", "activities", timeout=12.0)
        m = re.search(r"ResumedActivity.*?([A-Za-z0-9_.]+/[A-Za-z0-9_.]+)", out)
        return m.group(1).split("/")[0] if m else None

    def input_tap(self, x: int, y: int) -> bool:
        return self._adb("shell", "input", "tap", str(x), str(y), timeout=10.0)[0] == 0

    def input_swipe(self, x1: int, y1: int, x2: int, y2: int, duration_ms: int = 300) -> bool:
        return self._adb("shell", "input", "swipe", str(x1), str(y1), str(x2), str(y2),
                         str(duration_ms), timeout=15.0)[0] == 0

    def input_text(self, text: str) -> bool:
        safe = text.replace(" ", "%s").replace("'", "").replace('"', "")
        return self._adb("shell", "input", "text", safe, timeout=15.0)[0] == 0

    def keyevent(self, code: int) -> bool:
        return self._adb("shell", "input", "keyevent", str(code), timeout=10.0)[0] == 0

    def start_app(self, package: str) -> bool:
        rc, _, _ = self._adb("shell", "monkey", "-p", package, "-c",
                             "android.intent.category.LAUNCHER", "1", timeout=15.0)
        return rc == 0

    def open_url(self, url: str) -> bool:
        rc, _, _ = self._adb("shell", "am", "start", "-a", "android.intent.action.VIEW",
                             "-d", url, timeout=15.0)
        return rc == 0
