"""Hardware/resource awareness: pre-flight checks, job estimates, budgets.

Nothing expensive starts without passing configured limits (mission §15).
Distributed Android RAM is NOT treated as GPU VRAM — they are separate checks.
"""
from __future__ import annotations

import os
import shutil
import subprocess
from dataclasses import dataclass, field


class BudgetExceeded(RuntimeError):
    pass


class EnvironmentRejected(RuntimeError):
    def __init__(self, report: dict):
        super().__init__("environment rejected: " + "; ".join(
            f"{c['name']}={c['detail']}" for c in report.get("checks", []) if not c["ok"]))
        self.report = report


def gpu_info() -> list[dict]:
    try:
        out = subprocess.run(
            ["nvidia-smi", "--query-gpu=name,memory.total,memory.free", "--format=csv,noheader,nounits"],
            capture_output=True, text=True, timeout=10, check=True).stdout.strip()
    except (FileNotFoundError, subprocess.SubprocessError, OSError):
        return []
    gpus = []
    for line in out.splitlines():
        parts = [p.strip() for p in line.split(",")]
        if len(parts) >= 3:
            gpus.append({"name": parts[0], "vram_total_mb": float(parts[1]), "vram_free_mb": float(parts[2])})
    return gpus


def disk_free_gb(path: str | os.PathLike = ".") -> float:
    return shutil.disk_usage(path).free / 1e9


def ram_total_gb() -> float:
    try:
        return os.sysconf("SC_PAGE_SIZE") * os.sysconf("SC_PHYS_PAGES") / 1e9
    except (ValueError, OSError, AttributeError):
        return 0.0


@dataclass
class JobEstimate:
    model: str
    precision: str
    vram_gb: float
    storage_gb: float
    gpu_count: int
    train_hours: float
    cost_usd: float
    notes: list = field(default_factory=list)

    def to_dict(self) -> dict:
        return {k: v for k, v in self.__dict__.items()}


def estimate_training_job(spec, precision: str = "4bit_qloRA", steps: int = 2000,
                          gpu_count: int = 1, hourly_usd: float = 2.0) -> JobEstimate:
    """Rough pre-flight estimate. Heuristics, clearly labelled as estimates."""
    vram = float(spec.vram_gb.get(precision, spec.vram_gb.get("bf16", 24.0)))
    storage = float(spec.storage_gb) * 2.2          # weights + checkpoints + logs
    # ~1.2 min per 100 steps per 8B params on a single A100-class GPU (order of magnitude)
    param_num = float(spec.params.split("-")[0].replace("B", "") or 8) if spec.params else 8.0
    train_hours = (steps / 100.0) * (param_num / 8.0) * 1.2 / 60.0 / max(gpu_count, 1)
    notes = [
        "estimates only — measure with a 50-step pilot run before committing budget",
        f"VRAM figure assumes {precision}; activation overhead scales with seq length",
    ]
    return JobEstimate(spec.key, precision, round(vram, 1), round(storage, 1), gpu_count,
                       round(train_hours, 2), round(train_hours * hourly_usd, 2), notes)


def check_environment(require_gpu: bool = False, min_vram_gb: float = 0.0,
                      min_disk_gb: float = 0.0, min_ram_gb: float = 0.0,
                      path: str | os.PathLike = ".") -> dict:
    checks = []
    gpus = gpu_info()
    total_vram = sum(g["vram_total_mb"] for g in gpus) / 1024.0
    checks.append({"name": "gpu", "ok": (not require_gpu) or bool(gpus),
                   "detail": f"{len(gpus)} GPU(s), {total_vram:.1f} GB total" if gpus else
                             ("no GPU found (nvidia-smi unavailable)" if require_gpu else "not required")})
    checks.append({"name": "vram", "ok": total_vram >= min_vram_gb,
                   "detail": f"{total_vram:.1f} GB >= {min_vram_gb} GB required"})
    free = disk_free_gb(path)
    checks.append({"name": "disk", "ok": free >= min_disk_gb,
                   "detail": f"{free:.1f} GB free >= {min_disk_gb} GB required"})
    ram = ram_total_gb()
    checks.append({"name": "ram", "ok": ram >= min_ram_gb,
                   "detail": f"{ram:.1f} GB total >= {min_ram_gb} GB required "
                             "(host RAM — NOT interchangeable with GPU VRAM)"})
    return {"ok": all(c["ok"] for c in checks), "checks": checks, "gpus": gpus}


@dataclass
class Budget:
    max_gpu_hours: float = 8.0
    max_iterations: int = 3
    hourly_usd: float = 2.0
    spent_gpu_hours: float = 0.0

    def charge(self, hours: float) -> None:
        if self.spent_gpu_hours + hours > self.max_gpu_hours:
            raise BudgetExceeded(
                f"GPU-hour budget exceeded: {self.spent_gpu_hours + hours:.2f}h > {self.max_gpu_hours}h")
        self.spent_gpu_hours += hours

    def to_dict(self) -> dict:
        return dict(self.__dict__)
