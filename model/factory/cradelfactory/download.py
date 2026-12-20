"""Autonomous model downloader (mission §5).

- Downloads from official sources only (huggingface_hub when available).
- Resumable: hf_hub resumes partial snapshots; local copies use .partial markers.
- Integrity: per-file SHA-256 manifests; `verify()` detects missing/corrupt files.
- Dedupe: a verified manifest short-circuits re-downloads.
- Disk-space check before starting; HF_TOKEN honoured for gated models.
- Offline cache: an existing cache satisfies requests when offline=True.
Licensing: we fetch whatever the hub grants to the caller's token — never bypass.
"""
from __future__ import annotations

import hashlib
import json
import os
import shutil
import time
from pathlib import Path

from . import resources
from .registry import ModelSpec


class DownloadError(RuntimeError):
    pass


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


class ModelDownloader:
    def __init__(self, cache_dir: str | os.PathLike, offline: bool = False,
                 token_env: str = "HF_TOKEN", min_free_gb: float = 5.0):
        self.cache_dir = Path(cache_dir)
        self.offline = offline
        self.token_env = token_env
        self.min_free_gb = min_free_gb
        self.cache_dir.mkdir(parents=True, exist_ok=True)

    def _model_dir(self, spec: ModelSpec) -> Path:
        return self.cache_dir / spec.key

    def _manifest_path(self, spec: ModelSpec) -> Path:
        return self._model_dir(spec) / "MANIFEST.json"

    def status(self, spec: ModelSpec) -> dict:
        mp = self._manifest_path(spec)
        if not mp.exists():
            return {"state": "absent"}
        manifest = json.loads(mp.read_text())
        bad = self._corrupt(manifest)
        partial = list(self._model_dir(spec).rglob("*.partial"))
        if bad:
            return {"state": "corrupt", "files": bad}
        if partial:
            return {"state": "incomplete", "partial": [str(p) for p in partial]}
        return {"state": "complete", "sha256": manifest.get("manifest_sha256", "")}

    def _corrupt(self, manifest: dict) -> list[str]:
        bad = []
        for rel, meta in manifest.get("files", {}).items():
            p = self._model_dir(manifest["key"]) / rel
            if not p.exists() or _sha256(p) != meta["sha256"]:
                bad.append(rel)
        return bad

    def ensure(self, spec: ModelSpec, source_dir: str | os.PathLike | None = None) -> dict:
        """Make the model available locally; returns the manifest dict.

        source_dir: optional local source (testing / air-gapped mirrors). When
        omitted and not offline, downloads from the official HF repo.
        """
        st = self.status(spec)
        if st["state"] == "complete":
            return json.loads(self._manifest_path(spec).read_text())   # dedupe: no re-download

        free = resources.disk_free_gb(self.cache_dir)
        if free < self.min_free_gb:
            raise DownloadError(f"insufficient storage: {free:.1f} GB free < {self.min_free_gb} GB required")

        target = self._model_dir(spec)
        target.mkdir(parents=True, exist_ok=True)
        files: dict[str, dict] = {}

        if source_dir is not None:
            files = self._copy_local(Path(source_dir), target)
        elif self.offline:
            raise DownloadError(f"{spec.key} not in cache and offline=True — "
                                f"populate {target} first (never fake a download)")
        else:
            files = self._download_hf(spec, target)

        manifest = {
            "key": spec.key, "hf_id": spec.hf_id, "revision": spec.revision,
            "license": spec.license_name, "downloaded_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
            "files": files,
        }
        manifest["manifest_sha256"] = hashlib.sha256(
            json.dumps(files, sort_keys=True).encode()).hexdigest()
        self._manifest_path(spec).write_text(json.dumps(manifest, indent=2))
        # clear any stale partial markers
        for p in target.rglob("*.partial"):
            p.unlink()
        return manifest

    def _copy_local(self, src: Path, target: Path) -> dict[str, dict]:
        files = {}
        for p in sorted(src.rglob("*")):
            if not p.is_file():
                continue
            rel = str(p.relative_to(src))
            dest = target / rel
            dest.parent.mkdir(parents=True, exist_ok=True)
            partial = dest.with_suffix(dest.suffix + ".partial")
            shutil.copy2(p, partial)            # write-then-rename: incomplete copies are detectable
            partial.replace(dest)
            files[rel] = {"sha256": _sha256(dest), "bytes": dest.stat().st_size}
        return files

    def _download_hf(self, spec: ModelSpec, target: Path) -> dict[str, dict]:
        try:
            from huggingface_hub import snapshot_download
        except ImportError as exc:
            raise DownloadError("huggingface_hub required for network downloads: "
                                "python -m pip install -U 'huggingface_hub[cli]'") from exc
        token = os.environ.get(self.token_env)
        snapshot_download(
            repo_id=spec.hf_id, revision=spec.revision, local_dir=str(target),
            token=token, resume_download=True,   # resumable
        )
        files = {}
        for p in sorted(target.rglob("*")):
            if p.is_file() and p.name != "MANIFEST.json":
                files[str(p.relative_to(target))] = {"sha256": _sha256(p), "bytes": p.stat().st_size}
        return files

    def verify(self, spec: ModelSpec) -> list[str]:
        mp = self._manifest_path(spec)
        if not mp.exists():
            return ["MANIFEST.json missing"]
        return self._corrupt(json.loads(mp.read_text()))
