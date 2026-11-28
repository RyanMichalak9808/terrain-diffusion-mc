# Releases

Prebuilt jars for Minecraft 1.21.11 (Fabric), mod version 2.2.0.

## `-windows` jar (DirectML, no setup)

Download [`terrain-diffusion-mc-2.2.0-windows+1.21.11.jar`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/terrain-diffusion-mc-2.2.0-windows%2B1.21.11.jar) and put it in your `mods` folder.

## `-cuda` jar (NVIDIA, GTX 1070 / 10-series compatible, Windows only)

Download it from the GitHub Release:
**[terrain-diffusion-mc-2.2.0-cuda+1.21.11.jar](https://github.com/RyanMichalak9808/terrain-diffusion-mc/releases/download/v1.0/terrain-diffusion-mc-2.2.0-cuda%2B1.21.11.jar)** ([release page](https://github.com/RyanMichalak9808/terrain-diffusion-mc/releases/tag/v1.0)), then put it in your `mods` folder.

Alternative: the jar is also stored in this folder split into two parts (GitHub's 100 MB file limit). Download [`get-cuda-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/get-cuda-jar.bat) and double-click it to download, join and verify them.

Requires **CUDA 12.x** and **cuDNN 8.9.7** on PATH. See [`CUDA_INSTALL.md`](../CUDA_INSTALL.md).

This build uses ONNX Runtime 1.18.0 with its Linux and debug-symbol files removed to save space, so it only works on Windows.
SHA-256 of the joined jar: `87ad50922c278587d1253c1e6899d645b3b475d2a4c922e21a3e0a6313894309`
