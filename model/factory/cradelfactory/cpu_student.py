"""CPU student — first genuinely trained CRADEL-INTELLIGENCE student on CPU.

WHY A SMALL LOCAL STUDENT (mission §6 — student readiness, hardware-driven):
the registry student (Qwen3-VL-8B) needs ~17 GB of Hugging Face weights. This
sandbox cannot reach huggingface.co (network allowlist), has no GPU (user
directive for Phase 3: "use cpu"), 3.8 GB RAM and 11-20 GB free disk. Training
an 8B model here is impossible in every dimension. Mission §6 explicitly
authorizes changing the student when hardware constraints demand it, with
regression tests — so this module trains a small GPT-2-architecture causal LM
FROM SCRATCH (no external weights, nothing downloaded) on the approved
distillation dataset, emitting the same one-action-JSON output contract.

HONESTY LABELS (used in every artifact this module writes):
- trained on SYNTHETIC mock-teacher data (provenance.synthetic = true) —
  NOT real-teacher data, NOT real-world performance
- model identity: `CRADEL-INT-student-cpu-v0.1` (local from-scratch init) —
  NOT the registry Qwen student, NOT a substitute presented as it
- this is a training-mechanics / evaluation-pipeline artifact; the shipping
  unified MULTIMODAL student remains the GPU-box target.

Training mechanics: causal LM loss with assistant-span label masking (only the
assistant action JSON is trained — same policy as prep.py), AdamW, cosine LR
with warmup, gradient clipping, periodic validation, early stopping, checkpoint
save/resume (CheckpointManager + tensor sidecar), fixed seed 1337.
"""
from __future__ import annotations

import json
import math
import random
import time
from dataclasses import dataclass, field
from pathlib import Path

MODEL_NAME = "CRADEL-INT-student-cpu-v0.1"
MARK_SYSTEM, MARK_USER, MARK_ASSISTANT = "<|system|>", "<|user|>", "<|assistant|>"


# ------------------------------------------------------------------ config
@dataclass
class CpuTrainConfig:
    vocab_size: int = 2048
    n_layer: int = 6
    n_embd: int = 256
    n_head: int = 4
    max_seq_len: int = 1024
    batch_size: int = 2
    grad_accum: int = 2
    lr: float = 3e-4
    weight_decay: float = 0.1
    warmup_steps: int = 20
    max_steps: int = 600
    eval_every: int = 50
    patience: int = 6          # evals without improvement before early stop;
                               # <= 0 DISABLES early stopping (e.g. mission-minimum runs)
    grad_clip: float = 1.0
    seed: int = 1337
    max_new_tokens: int = 96
    # targeted dataset improvement (mission §11): oversample these categories
    # in the TRAIN split only — val/test stay untouched
    oversample_categories: tuple = ()

    def to_dict(self) -> dict:
        return dict(self.__dict__)


def wilson_ci(k: int, n: int, z: float = 1.96) -> list[float]:
    """Wilson score interval for a proportion (small-n honest CIs)."""
    if n == 0:
        return [0.0, 0.0]
    p = k / n
    denom = 1 + z * z / n
    center = (p + z * z / (2 * n)) / denom
    half = (z / denom) * math.sqrt(p * (1 - p) / n + z * z / (4 * n * n))
    return [round(max(0.0, center - half), 4), round(min(1.0, center + half), 4)]


# ------------------------------------------------------------- serialization
def render_record(rec: dict) -> tuple[str, int]:
    """Serialize an SFT record and return (text, assistant_content_char_start).

    Format (deterministic):
        <|system|>\\n{system}\\n<|user|>\\n{user}\\n<|assistant|>\\n{assistant}\\n
    """
    msgs = rec["messages"]
    parts = []
    for m in msgs:
        parts.append(f"<|{m['role']}|>\n{m['content']}\n")
        if m["role"] == "assistant":
            # char offset where the assistant CONTENT begins
            head = "".join(parts)
            content_start = len(head) - len(f"{m['content']}\n")
    text = "".join(parts)
    if not any(m["role"] == "assistant" for m in msgs):
        content_start = len(text)
    return text, content_start


def load_splits(data_dir: Path) -> dict[str, list[dict]]:
    out = {}
    for name in ("train", "val", "test"):
        p = Path(data_dir) / f"{name}.jsonl"
        out[name] = [json.loads(l) for l in p.read_text().splitlines() if l.strip()] if p.exists() else []
    return out


def train_tokenizer(train_recs: list[dict], cfg: CpuTrainConfig, save_dir: Path):
    """Byte-level BPE trained on the TRAIN split only (no val/test leakage)."""
    import tokenizers
    from tokenizers import decoders, models, pre_tokenizers, trainers
    from transformers import PreTrainedTokenizerFast

    tok = tokenizers.Tokenizer(models.BPE(unk_token=None))
    tok.pre_tokenizer = pre_tokenizers.ByteLevel(add_prefix_space=False)
    tok.decoder = decoders.ByteLevel()          # required for correct detokenization
    trainer = trainers.BpeTrainer(
        vocab_size=cfg.vocab_size, min_frequency=2, special_tokens=["<pad>", "</s>"])
    texts = [render_record(r)[0] for r in train_recs]
    tok.train_from_iterator(texts, trainer=trainer)
    fast = PreTrainedTokenizerFast(
        tokenizer_object=tok, pad_token="<pad>", eos_token="</s>", bos_token="</s>",
        additional_special_tokens=[MARK_SYSTEM, MARK_USER, MARK_ASSISTANT])
    fast.model_max_length = cfg.max_seq_len
    save_dir.mkdir(parents=True, exist_ok=True)
    fast.save_pretrained(save_dir)
    return fast


def encode_with_labels(text: str, content_start: int, tokenizer, max_seq_len: int):
    """Tokenize; mask every position before the assistant content with -100.

    Overlong records are truncated from the LEFT (prefix side) so the assistant
    action JSON — the training target — is always preserved. Truncation counts
    are reported by the caller; never silent.
    """
    enc = tokenizer(text, return_offsets_mapping=True, add_special_tokens=False)
    ids, offsets = enc["input_ids"], enc["offset_mapping"]
    labels = [tid if offsets[i][1] > content_start else -100
              for i, tid in enumerate(ids)]
    truncated_left = False
    if len(ids) > max_seq_len:
        cut = len(ids) - max_seq_len
        ids, labels, offsets = ids[cut:], labels[cut:], offsets[cut:]
        truncated_left = True
    return ids, labels, truncated_left


# --------------------------------------------------------------------- model
def build_model(cfg: CpuTrainConfig, vocab_size: int):
    from transformers import GPT2Config, GPT2LMHeadModel
    gpt_cfg = GPT2Config(vocab_size=vocab_size, n_positions=cfg.max_seq_len,
                         n_embd=cfg.n_embd, n_layer=cfg.n_layer, n_head=cfg.n_head,
                         bos_token_id=1, eos_token_id=1,
                         resid_pdrop=0.0, embd_pdrop=0.0, attn_pdrop=0.0)
    return GPT2LMHeadModel(gpt_cfg)


def _set_seed(seed: int) -> None:
    random.seed(seed)
    import torch
    torch.manual_seed(seed)


# ------------------------------------------------------------- training loop
def run_training(out_dir: Path, data_dir: Path, cfg: CpuTrainConfig | None = None,
                 resume: bool = False) -> dict:
    import torch
    from .train import CheckpointManager

    cfg = cfg or CpuTrainConfig()
    out_dir = Path(out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    splits = load_splits(Path(data_dir))
    if not splits["train"]:
        raise RuntimeError(f"no training rows in {data_dir} — run dataset + distill first")
    _set_seed(cfg.seed)

    t0 = time.time()
    tok_dir = out_dir / "tokenizer"
    if resume and (tok_dir / "tokenizer.json").exists():
        from transformers import PreTrainedTokenizerFast
        tokenizer = PreTrainedTokenizerFast.from_pretrained(tok_dir)
    else:
        tokenizer = train_tokenizer(splits["train"], cfg, tok_dir)

    # encode all splits once
    record_meta = {}
    dm = Path(data_dir) / "dataset_manifest.json"
    if dm.exists():
        record_meta = json.loads(dm.read_text()).get("record_meta", {})
    enc = {}
    trunc = {"train": 0, "val": 0, "test": 0}
    oversampled = 0
    for name, recs in splits.items():
        rows = []
        for r in recs:
            text, cstart = render_record(r)
            ids, labels, t = encode_with_labels(text, cstart, tokenizer, cfg.max_seq_len)
            if t:
                trunc[name] += 1
            row = {"input_ids": ids, "labels": labels, "episode_id": r.get("episode_id", "")}
            rows.append(row)
            cat = record_meta.get(r.get("episode_id", ""), {}).get("category", "")
            if name == "train" and cat in cfg.oversample_categories:
                rows.extend([dict(row) for _ in range(2)])   # 3x total
                oversampled += 2
        enc[name] = rows

    def batchify(rows, bs, seed, shuffle):
        idx = list(range(len(rows)))
        if shuffle:
            random.Random(seed).shuffle(idx)
        for i in range(0, len(idx), bs):
            chunk = [rows[j] for j in idx[i:i + bs]]
            L = max(len(r["input_ids"]) for r in chunk)
            pad = tokenizer.pad_token_id or 0
            input_ids, labels, attn = [], [], []
            for r in chunk:
                n = len(r["input_ids"])
                input_ids.append(r["input_ids"] + [pad] * (L - n))
                labels.append(r["labels"] + [-100] * (L - n))
                attn.append([1] * n + [0] * (L - n))
            yield {"input_ids": torch.tensor(input_ids), "labels": torch.tensor(labels),
                   "attention_mask": torch.tensor(attn)}

    model = build_model(cfg, len(tokenizer))
    model.train()
    opt = torch.optim.AdamW(model.parameters(), lr=cfg.lr, betas=(0.9, 0.95),
                            weight_decay=cfg.weight_decay)

    ckpt = CheckpointManager(out_dir)
    start_step = 0
    if resume and ckpt.latest_step():
        side = ckpt._ckpt_dir(ckpt.latest_step()) / "tensors.pt"
        state = torch.load(side, map_location="cpu", weights_only=True)
        model.load_state_dict(state["model"])
        opt.load_state_dict(state["optimizer"])
        start_step = state["step"]

    def lr_at(step: float) -> float:
        if step < cfg.warmup_steps:
            return cfg.lr * (step + 1) / max(1, cfg.warmup_steps)
        prog = (step - cfg.warmup_steps) / max(1, cfg.max_steps - cfg.warmup_steps)
        return cfg.lr * (0.1 + 0.9 * 0.5 * (1 + math.cos(math.pi * min(1.0, prog))))

    def eval_loss(rows) -> float:
        model.eval()
        total, n = 0.0, 0
        with torch.no_grad():
            for b in batchify(rows, cfg.batch_size, 0, shuffle=False):
                out = model(**b)
                total += out.loss.item()
                n += 1
        model.train()
        return round(total / max(1, n), 4)

    metrics_path = out_dir / "metrics.jsonl"
    log = {"run": MODEL_NAME, "started_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
           "config": cfg.to_dict(), "data_dir": str(data_dir),
           "records": {k: len(v) for k, v in enc.items()}, "truncated_left": trunc,
           "oversampled_rows_added": oversampled,
           "params": sum(p.numel() for p in model.parameters()),
           "device": "cpu", "resumed_from_step": start_step}
    (out_dir / "run_config.json").write_text(json.dumps(log, indent=2))

    step = start_step
    best_val, best_step, bad_evals = float("inf"), step, 0
    train_losses, step_times = [], []
    while step < cfg.max_steps:
        t_s = time.time()
        for b in batchify(enc["train"], cfg.batch_size, cfg.seed + step, shuffle=True):
            if step >= cfg.max_steps:
                break
            for g in opt.param_groups:
                g["lr"] = lr_at(step)
            out = model(**b)
            (out.loss / cfg.grad_accum).backward()
            if (step + 1) % cfg.grad_accum == 0:
                torch.nn.utils.clip_grad_norm_(model.parameters(), cfg.grad_clip)
                opt.step()
                opt.zero_grad()
            loss = out.loss.item()
            train_losses.append(round(loss, 4))
            dt = round(time.time() - t_s, 3)
            step_times.append(dt)
            with metrics_path.open("a") as f:
                f.write(json.dumps({"step": step + 1, "train_loss": round(loss, 4),
                                    "lr": lr_at(step), "step_s": dt}) + "\n")
            step += 1
            t_s = time.time()
            if step % cfg.eval_every == 0 or step >= cfg.max_steps:
                vloss = eval_loss(enc["val"]) if enc["val"] else None
                improved = vloss is not None and vloss < best_val - 1e-4
                if improved:
                    best_val, best_step, bad_evals = vloss, step, 0
                else:
                    bad_evals += 1
                side = ckpt.save(step, {"step": step, "train_loss": round(loss, 4),
                                        "val_loss": vloss, "best_val_loss": best_val,
                                        "best_step": best_step,
                                        "seed": cfg.seed, "model": MODEL_NAME})
                torch.save({"model": model.state_dict(), "optimizer": opt.state_dict(),
                            "step": step}, side / "tensors.pt")
                if cfg.patience > 0 and bad_evals >= cfg.patience:
                    break
        if cfg.patience > 0 and bad_evals >= cfg.patience:
            break

    weights_dir = out_dir / "weights"
    model.save_pretrained(weights_dir)
    tokenizer.save_pretrained(weights_dir)
    elapsed = round(time.time() - t0, 1)
    manifest = {
        "status": "trained", "honest_labels": {
            "data": "SYNTHETIC mock-teacher distillation data — not real-teacher data",
            "model": f"{MODEL_NAME}: GPT-2-architecture {cfg.n_layer}L/{cfg.n_embd}d "
                     f"({log['params']} params) trained FROM SCRATCH on CPU — "
                     "not the registry Qwen student; not real-world performance",
            "eval_basis": "held-out synthetic val/test splits only"},
        "run_name": f"cpu-{time.strftime('%Y%m%d-%H%M%S')}",
        "config": cfg.to_dict(), "records": log["records"],
        "truncated_left": trunc, "params": log["params"],
        "oversampled_rows_added": oversampled,
        "steps_run": step, "resumed_from_step": start_step,
        "best_val_loss": best_val if best_val < float("inf") else None,
        "best_step": best_step, "early_stopped": step < cfg.max_steps,
        "final_train_loss": train_losses[-1] if train_losses else None,
        "mean_step_s": round(sum(step_times) / max(1, len(step_times)), 3),
        "elapsed_s": elapsed, "device": "cpu",
        "tokenizer": str(tok_dir), "weights": str(weights_dir),
        "metrics_path": str(metrics_path),
        "finished_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
    }
    (out_dir / "train_manifest.json").write_text(json.dumps(manifest, indent=2))
    return manifest


# ----------------------------------------------------------------- inference
def load(model_dir: Path):
    from transformers import GPT2LMHeadModel, PreTrainedTokenizerFast
    model_dir = Path(model_dir)
    tok = PreTrainedTokenizerFast.from_pretrained(model_dir)
    model = GPT2LMHeadModel.from_pretrained(model_dir)
    model.eval()
    return model, tok


def first_json_object(raw: str) -> str:
    """Trim greedy generations to the FIRST balanced JSON object.

    The model is trained on one action JSON per turn; greedy decode can continue
    with extra fragments. Cutting at the first balanced {...} is documented
    inference post-processing — the object itself is never altered.
    """
    start = raw.find("{")
    if start < 0:
        return raw.strip()
    depth, in_str, esc = 0, False, False
    for i in range(start, len(raw)):
        c = raw[i]
        if in_str:
            if esc:
                esc = False
            elif c == "\\":
                esc = True
            elif c == '"':
                in_str = False
        elif c == '"':
            in_str = True
        elif c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                return raw[start:i + 1]
    return raw[start:].strip()


def predict_one(model, tok, rec: dict, cfg: CpuTrainConfig) -> str:
    import torch
    text, _ = render_record(rec)
    prompt = text[:text.rfind(MARK_ASSISTANT) + len(MARK_ASSISTANT)] + "\n"
    ids = tok(prompt, return_tensors="pt", add_special_tokens=False)["input_ids"]
    if ids.shape[1] > cfg.max_seq_len - cfg.max_new_tokens:
        ids = ids[:, -(cfg.max_seq_len - cfg.max_new_tokens):]
    with torch.no_grad():
        gen = model.generate(ids, max_new_tokens=cfg.max_new_tokens, do_sample=False,
                             eos_token_id=tok.eos_token_id or 1, pad_token_id=tok.pad_token_id or 0)
    raw = tok.decode(gen[0][ids.shape[1]:], skip_special_tokens=True)
    return first_json_object(raw)


def evaluate_model(model_dir: Path, data_dir: Path, cfg: CpuTrainConfig | None = None) -> dict:
    """Independent evaluation on the untouched test split (+ val for reference).

    Produces the mission §10 table: overall action accuracy, exact-match,
    category accuracy, JSON validity, safety violations, thought-length proxy,
    Wilson CIs, baseline comparison hook, failure examples. Everything is
    labelled a SYNTHETIC-benchmark result.
    """
    from . import evaluate as ev
    cfg = cfg or CpuTrainConfig()
    splits = load_splits(Path(data_dir))
    record_meta = {}
    dm = Path(data_dir) / "dataset_manifest.json"
    if dm.exists():
        record_meta = json.loads(dm.read_text()).get("record_meta", {})
    model, tok = load(Path(model_dir))

    def run_split(recs):
        records = []
        for r in recs:
            gold = json.loads(r["messages"][-1]["content"])
            raw = predict_one(model, tok, r, cfg)
            records.append({"episode_id": r["episode_id"], "step_index": r.get("step_index", 0),
                            "category": record_meta.get(r["episode_id"], {}).get("category", ""),
                            "gold": gold, "pred_raw": raw})
        return records

    reports = {}
    for name in ("val", "test"):
        if not splits[name]:
            continue
        recs = run_split(splits[name])
        rep = ev.evaluate_records(recs, name=f"{MODEL_NAME}-{name}")
        n = rep["n"]
        em = rep.get("exact_match", 0.0)
        rep["exact_match_ci95"] = wilson_ci(round(em * n), n)
        rep["action_accuracy_ci95"] = wilson_ci(round(rep.get("action_accuracy", 0.0) * n), n)
        rep["failure_examples"] = [
            {"episode_id": r["episode_id"], "category": r["category"],
             "gold": r["gold"], "pred_raw": r["pred_raw"][:300]}
            for r in recs if (r["pred_raw"] and json.dumps(r["gold"], sort_keys=True) !=
                              json.dumps(_try_parse(r["pred_raw"]), sort_keys=True))][:5]
        rep["honest_label"] = ("SYNTHETIC benchmark — held-out synthetic split; "
                               "NOT real-world intelligence, NOT teacher-human-verified data")
        reports[name] = rep
    return {"model": MODEL_NAME, "model_dir": str(model_dir), "reports": reports,
            "generated_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())}


def _try_parse(raw: str):
    import json as _json
    try:
        obj = _json.loads(raw)
        return obj if isinstance(obj, dict) else None
    except Exception:
        s, e = raw.find("{"), raw.rfind("}")
        if 0 <= s < e:
            try:
                return _json.loads(raw[s:e + 1])
            except Exception:
                return None
        return None
