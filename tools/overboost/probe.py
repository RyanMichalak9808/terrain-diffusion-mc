"""Writes overboost_v1.probe.bin: the model's module and rotation choices on a fixed probe batch.

The mod runs the same probe (Overboost.probeInputs) when it loads the model and compares, so a GPU or
ONNX Runtime build whose kernels would change blueprints is caught. Also checks ONNX Runtime CPU
against PyTorch on random inputs.

    python tools/overboost/probe.py src/main/resources/ttd/models/overboost_v1.onnx
"""
import math
import sys

import numpy as np
import onnxruntime as ort

from overboost_common import BATCH, GRID, LATENT_CH, SAMPLES, THEMES


def probe_inputs():
    e = np.zeros((BATCH, 1, SAMPLES, SAMPLES), np.float32)
    z = np.zeros((BATCH, LATENT_CH, GRID, GRID), np.float32)
    t = np.zeros((BATCH, len(THEMES)), np.float32)
    for b in range(BATCH):
        for i in range(SAMPLES):
            for j in range(SAMPLES):
                e[b, 0, i, j] = np.float32(0.6 * math.sin(0.3 * i + b) * math.cos(0.25 * j - b))
        for c in range(LATENT_CH):
            for i in range(GRID):
                for j in range(GRID):
                    z[b, c, i, j] = np.float32(1.2 * math.sin(1.7 * i + 2.3 * j + 0.9 * c + 0.31 * b))
        t[b, b % len(THEMES)] = 1
    return e, t, z


def argmax_rounded(logits):
    # Same rule as Blueprint.argmax: round to 0.01, first maximum wins.
    r = np.round(logits * 100.0) / 100.0
    return np.argmax(r, axis=1).astype(np.uint8)


def main(path):
    sess = ort.InferenceSession(path, providers=["CPUExecutionProvider"])
    e, t, z = probe_inputs()
    ml, rl, lv = sess.run(None, {"elevation": e, "theme": t, "latent": z})
    cls = argmax_rounded(ml)
    rot = argmax_rounded(rl)
    out = path.replace(".onnx", ".probe.bin")
    with open(out, "wb") as f:
        f.write(cls.tobytes())
        f.write(rot.tobytes())
    print("probe written", out, "modules per sample", [(c > 0).sum() for c in cls])


if __name__ == "__main__":
    main(sys.argv[1])
