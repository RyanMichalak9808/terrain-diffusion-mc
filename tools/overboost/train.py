"""Trains Overboost on synthetic terrain + teacher blueprints and exports overboost_v1.onnx (FP32).

CPU is enough: the model has ~1.7M parameters and works on a 16x16 grid.

    python tools/overboost/train.py --out src/main/resources/ttd/models/overboost_v1.onnx

The export is pinned for the CUDA build's ONNX Runtime 1.18.0 (cuDNN 8.9.7): opset 17, IR version 8,
static batch 8, FP32 only, and only Conv/ConvTranspose/BatchNorm (folded)/Relu/Concat/Add/Mul/Expand.
"""
import argparse
import json
import math
import os
import time
from multiprocessing import Pool

import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F

from overboost_common import (BATCH, GRID, LATENT_CH, MODULES, SAMPLES, THEMES, encode_elevation, synth_terrain,
                              teacher)

N_CLASSES = len(MODULES)


def _make(args):
    seed, count = args
    rng = np.random.default_rng(seed)
    elev = np.zeros((count, 1, SAMPLES, SAMPLES), np.float32)
    theme = np.zeros((count, len(THEMES)), np.float32)
    lat = np.zeros((count, LATENT_CH, GRID, GRID), np.float32)
    cls = np.zeros((count, GRID, GRID), np.int64)
    rot = np.zeros((count, GRID, GRID), np.int64)
    lev = np.zeros((count, GRID, GRID), np.float32)
    for i in range(count):
        t = i % len(THEMES)
        h = synth_terrain(rng, t)
        z = rng.normal(size=(LATENT_CH, GRID, GRID)).astype(np.float32)
        c, r, l = teacher(h, t, z)
        elev[i, 0] = encode_elevation(h)
        theme[i, t] = 1
        lat[i] = z
        cls[i], rot[i], lev[i] = c, r, l
    return elev, theme, lat, cls, rot, lev


def make_dataset(n, seed, workers=4):
    chunk = 1000
    jobs = [(seed * 100003 + k, min(chunk, n - k * chunk)) for k in range(math.ceil(n / chunk))]
    with Pool(workers) as p:
        parts = p.map(_make, jobs)
    return [np.concatenate([part[i] for part in parts]) for i in range(6)]


def block(cin, cout):
    return nn.Sequential(nn.Conv2d(cin, cout, 3, padding=1), nn.BatchNorm2d(cout), nn.ReLU(inplace=True),
                         nn.Conv2d(cout, cout, 3, padding=1), nn.BatchNorm2d(cout), nn.ReLU(inplace=True))


class Overboost(nn.Module):
    """Conditional U-Net: elevation stem (32->16), theme + latent concatenated, 16->8->4->2 and back."""

    def __init__(self, c=(48, 96, 128, 160)):
        super().__init__()
        n_theme = len(THEMES)
        self.stem = nn.Sequential(nn.Conv2d(1, 24, 3, padding=1), nn.ReLU(inplace=True),
                                  nn.Conv2d(24, 24, 3, stride=2, padding=1), nn.ReLU(inplace=True))
        cin = 24 + LATENT_CH + n_theme
        self.e1 = block(cin, c[0])
        self.e2 = block(c[0], c[1])
        self.e3 = block(c[1], c[2])
        self.mid = block(c[2], c[3])
        self.theme_mid = nn.Linear(n_theme, c[3])
        self.u3 = nn.ConvTranspose2d(c[3], c[2], 2, stride=2)
        self.d3 = block(c[2] * 2, c[2])
        self.u2 = nn.ConvTranspose2d(c[2], c[1], 2, stride=2)
        self.d2 = block(c[1] * 2, c[1])
        self.u1 = nn.ConvTranspose2d(c[1], c[0], 2, stride=2)
        self.d1 = block(c[0] * 2 + cin, c[0])
        self.head = nn.Conv2d(c[0], N_CLASSES + 4 + 1, 1)

    def forward(self, elevation, theme, latent):
        s = self.stem(elevation)
        t = theme[:, :, None, None].expand(-1, -1, GRID, GRID)
        x0 = torch.cat([s, latent, t], dim=1)
        x1 = self.e1(x0)
        x2 = self.e2(F.max_pool2d(x1, 2))
        x3 = self.e3(F.max_pool2d(x2, 2))
        m = self.mid(F.max_pool2d(x3, 2)) + self.theme_mid(theme)[:, :, None, None]
        y = self.d3(torch.cat([self.u3(m), x3], 1))
        y = self.d2(torch.cat([self.u2(y), x2], 1))
        y = self.d1(torch.cat([self.u1(y), x1, x0], 1))
        out = self.head(y)
        return out[:, :N_CLASSES], out[:, N_CLASSES:N_CLASSES + 4], out[:, N_CLASSES + 4:]


def losses(model, batch, class_w):
    elev, theme, lat, cls, rot, lev = batch
    ml, rl, lv = model(elev, theme, lat)
    occ = (cls > 0).float()
    l_cls = F.cross_entropy(ml, cls, weight=class_w)
    l_rot = (F.cross_entropy(rl, rot, reduction="none") * occ).sum() / occ.sum().clamp(min=1)
    l_lev = (F.smooth_l1_loss(lv[:, 0], lev, reduction="none") * occ).sum() / occ.sum().clamp(min=1)
    return l_cls + 0.5 * l_rot + 0.5 * l_lev, (ml, rl, lv)


@torch.no_grad()
def evaluate(model, data, class_w):
    model.eval()
    elev, theme, lat, cls, rot, lev = data
    n = len(cls)
    stats = {"cell_acc": 0, "occ_iou": 0, "rot_acc": 0, "lev_mae": 0, "count_err": 0}
    per_theme = np.zeros((len(THEMES), 2))
    for i in range(0, n, 512):
        b = [torch.from_numpy(a[i:i + 512]) for a in data]
        ml, rl, lv = model(b[0], b[1], b[2])
        pc = ml.argmax(1)
        pr = rl.argmax(1)
        occ_t = b[3] > 0
        occ_p = pc > 0
        stats["cell_acc"] += (pc == b[3]).float().mean(dim=(1, 2)).sum().item()
        inter = (occ_t & occ_p).float().sum(dim=(1, 2))
        union = (occ_t | occ_p).float().sum(dim=(1, 2)).clamp(min=1)
        stats["occ_iou"] += (inter / union).sum().item()
        stats["rot_acc"] += (((pr == b[4]) & occ_t).float().sum(dim=(1, 2)) / occ_t.float().sum(dim=(1, 2)).clamp(min=1)).sum().item()
        stats["lev_mae"] += (((lv[:, 0] - b[5]).abs() * occ_t).sum(dim=(1, 2)) / occ_t.float().sum(dim=(1, 2)).clamp(min=1)).sum().item()
        stats["count_err"] += (occ_p.sum(dim=(1, 2)) - occ_t.sum(dim=(1, 2))).abs().float().sum().item()
        th = b[1].argmax(1).numpy()
        acc = (pc == b[3]).float().mean(dim=(1, 2)).numpy()
        for k in range(len(th)):
            per_theme[th[k]] += (acc[k], 1)
    model.train()
    out = {k: v / n for k, v in stats.items()}
    out["cell_acc_by_theme"] = {THEMES[t]: per_theme[t, 0] / max(1, per_theme[t, 1]) for t in range(len(THEMES))}
    return out


def export(model, path):
    import onnx
    model.eval()
    dummy = (torch.zeros(BATCH, 1, SAMPLES, SAMPLES), torch.zeros(BATCH, len(THEMES)), torch.zeros(BATCH, LATENT_CH, GRID, GRID))
    tmp = path + ".tmp"
    kwargs = dict(input_names=["elevation", "theme", "latent"], output_names=["module_logits", "rotation_logits", "level"],
                  opset_version=17, do_constant_folding=True)
    try:
        torch.onnx.export(model, dummy, tmp, dynamo=False, **kwargs)
    except TypeError:
        torch.onnx.export(model, dummy, tmp, **kwargs)
    m = onnx.load(tmp, load_external_data=True)
    m.ir_version = 8  # ONNX Runtime 1.18 reads IR <= 9; 8 is what opset 17 shipped with
    m.producer_name = "ttd-overboost"
    m.doc_string = "Overboost v1: TTD mega-structure blueprint model (FP32, batch 8, 16x16 module grid)"
    onnx.checker.check_model(m)
    onnx.save(m, path)
    os.remove(tmp)
    if os.path.exists(tmp + ".data"):
        os.remove(tmp + ".data")
    ops = sorted({n.op_type for n in m.graph.node})
    return ops


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--train", type=int, default=48000)
    ap.add_argument("--val", type=int, default=4000)
    ap.add_argument("--epochs", type=int, default=24)
    ap.add_argument("--batch", type=int, default=128)
    ap.add_argument("--seed", type=int, default=7)
    ap.add_argument("--report", default=None)
    a = ap.parse_args()
    torch.manual_seed(a.seed)
    torch.set_num_threads(max(1, os.cpu_count() or 1))
    t0 = time.time()
    train = make_dataset(a.train, a.seed)
    val = make_dataset(a.val, a.seed + 1)
    print(f"data {a.train}+{a.val} in {time.time() - t0:.0f}s", flush=True)
    counts = np.bincount(train[3].ravel(), minlength=N_CLASSES).astype(np.float64)
    class_w = torch.tensor(np.clip((counts.sum() / (N_CLASSES * np.maximum(counts, 1))) ** 0.5, 0.2, 6.0), dtype=torch.float32)
    model = Overboost()
    params = sum(p.numel() for p in model.parameters())
    print(f"parameters {params:,}", flush=True)
    opt = torch.optim.AdamW(model.parameters(), lr=2e-3, weight_decay=1e-4)
    steps = a.epochs * math.ceil(a.train / a.batch)
    sched = torch.optim.lr_scheduler.OneCycleLR(opt, max_lr=2e-3, total_steps=steps, pct_start=0.1)
    tensors = [torch.from_numpy(x) for x in train]
    history = []
    for ep in range(a.epochs):
        perm = torch.randperm(a.train)
        tot = 0.0
        for i in range(0, a.train, a.batch):
            idx = perm[i:i + a.batch]
            loss, _ = losses(model, [t[idx] for t in tensors], class_w)
            opt.zero_grad()
            loss.backward()
            opt.step()
            sched.step()
            tot += loss.item() * len(idx)
        ev = evaluate(model, val, class_w)
        history.append({"epoch": ep + 1, "loss": tot / a.train, **ev})
        print(f"epoch {ep + 1} loss {tot / a.train:.4f} val {json.dumps(ev)} t={time.time() - t0:.0f}s", flush=True)
    ops = export(model, a.out)
    size = os.path.getsize(a.out)
    print(f"exported {a.out} ({size / 1e6:.2f} MB), ops {ops}", flush=True)
    torch.save(model.state_dict(), a.out.replace(".onnx", ".pt") if a.report is None else os.path.join(os.path.dirname(a.report), "overboost_v1.pt"))
    if a.report:
        with open(a.report, "w") as f:
            json.dump({"parameters": params, "bytes": size, "ops": ops, "history": history}, f, indent=1)


if __name__ == "__main__":
    main()
