# Releases

Prebuilt jars for Minecraft 1.21.11 (Fabric), mod version 2.2.0.

| File | GPU backend | Where |
|------|-------------|-------|
| `terrain-diffusion-mc-2.2.0-windows+1.21.11.jar` | DirectML (Windows, no setup) | this folder |
| `terrain-diffusion-mc-2.2.0-cuda+1.21.11.jar` | CUDA 12 + cuDNN 8 (GTX 10-series compatible) | [GitHub Release `v2.2.0-gtx1070`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/releases/tag/v2.2.0-gtx1070) |

The `-cuda` jar (~367 MB) is too large to store in git (GitHub's 100 MB file limit), so it is only attached to the release.

The `-cuda` jar uses ONNX Runtime 1.18.0 and needs **CUDA 12.x** and **cuDNN 8.9.7** on PATH. See [`CUDA_INSTALL.md`](../CUDA_INSTALL.md).
