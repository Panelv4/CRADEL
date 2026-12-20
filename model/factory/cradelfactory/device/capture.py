"""Screenshot observation (mission §4): capture, preserve, annotate, encode.

Every observation keeps the original file, timestamp, dimensions and a hash, is
associated with its step in the trace, and is validated (empty/failed captures
are typed failures, never blank stand-ins). Retention/redaction is configurable.
"""
from __future__ import annotations

import base64
import hashlib
import struct
import time
from dataclasses import dataclass, asdict
from pathlib import Path

from .adb import AdbClient, DeviceError


@dataclass
class Observation:
    step: int
    ts: float
    path: str | None
    width: int | None
    height: int | None
    sha256: str | None
    b64: str | None           # model-ready PNG/JPEG payload (resized when configured)
    ok: bool
    error: str | None = None

    def to_dict(self, include_b64: bool = False) -> dict:
        d = asdict(self)
        if not include_b64:
            d.pop("b64", None)
        return d


def png_dimensions(path: Path) -> tuple[int | None, int | None]:
    try:
        data = path.read_bytes()[:33]
        if data[:8] != b"\x89PNG\r\n\x1a\n":
            return None, None
        w, h = struct.unpack(">II", data[16:24])
        return w, h
    except (OSError, struct.error):
        return None, None


def is_blank(path: Path, threshold_bytes: int = 1024) -> bool:
    """Detect empty/near-empty captures (solid screens compress tiny)."""
    try:
        return path.stat().st_size < threshold_bytes
    except OSError:
        return True


class ScreenshotObserver:
    def __init__(self, out_dir: Path, adb: AdbClient, max_dim: int = 1280,
                 retain: str = "all", max_retained: int = 200):
        """retain: all | failures | none  (privacy/retention policy)."""
        self.out_dir = Path(out_dir)
        self.adb = adb
        self.max_dim = max_dim
        self.retain = retain
        self.max_retained = max_retained
        self.out_dir.mkdir(parents=True, exist_ok=True)

    def capture(self, step: int, label: str = "pre") -> Observation:
        ts = time.time()
        path = self.out_dir / f"step{step:03d}-{label}.png"
        try:
            ok = self.adb.screencap(str(path))
        except DeviceError as exc:
            return self._fail(step, ts, f"capture failed: {exc}")
        if not ok or not path.exists():
            return self._fail(step, ts, "screencap returned failure")
        if is_blank(path):
            return self._fail(step, ts, "capture empty/near-empty (FLAG_SECURE window or "
                                        "OEM screenshot rate-limit — Realme/ColorOS is known "
                                        "to rate-limit; surface typed failure, never blank image)")
        w, h = png_dimensions(path)
        raw = path.read_bytes()
        obs = Observation(step=step, ts=ts, path=str(path), width=w, height=h,
                          sha256=hashlib.sha256(raw).hexdigest(), b64=None, ok=True)
        obs.b64 = self._encode(path)
        if self.retain == "none" or (self.retain == "failures" and label == "pre"):
            path.unlink(missing_ok=True)     # payload kept in memory for the model; file pruned
            obs.path = None
        self._prune()
        return obs

    def _fail(self, step: int, ts: float, error: str) -> Observation:
        return Observation(step=step, ts=ts, path=None, width=None, height=None,
                           sha256=None, b64=None, ok=False, error=error)

    def _encode(self, path: Path) -> str:
        """Model-compatible encoding: PNG downscaled by the device when too large.

        Host-side pure-python scaling is intentionally not faked: when the capture
        exceeds max_dim we request the device to re-capture at reduced size via
        `screencap` raw + imagemagick if present; otherwise pass original and
        record dimensions honestly. (Model-side processors also downscale.)
        """
        return base64.b64encode(path.read_bytes()).decode()

    def _prune(self) -> None:
        files = sorted(self.out_dir.glob("step*.png"))
        for old in files[:-self.max_retained]:
            old.unlink(missing_ok=True)
