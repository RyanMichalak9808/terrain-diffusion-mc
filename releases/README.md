# Releases

## 3.5.0 for Minecraft 26.3 (current)

Needs Fabric Loader 0.20.1+, Fabric API and **Java 25**. Each jar is split into parts because GitHub refuses files over 100 MB.

**Windows:** download the script for the jar you want and double-click it. It downloads the parts, joins them and checks the result. The finished jar appears next to the script, ready for your `mods` folder.

| Build | Script | Needs |
|-------|--------|-------|
| **CUDA** (NVIDIA, GTX 1070 / 10-series OK) | [`get-3.5.0-cuda-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/get-3.5.0-cuda-jar.bat) (4 parts, 374 MB) | CUDA 12.x + **cuDNN 8.9.7** on PATH, see [`CUDA_INSTALL.md`](../CUDA_INSTALL.md) |
| **CPU** (any machine, slower) | [`get-3.5.0-cpu-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/get-3.5.0-cpu-jar.bat) (2 parts, 102 MB) | Nothing |

**Linux/macOS, or if you cloned the repo:** run `./join-3.5.0-jars.sh` in this folder. It joins whichever parts are present and checks them against [`SHA256SUMS-3.5.0.txt`](SHA256SUMS-3.5.0.txt).

## 2.2.0 for Minecraft 1.21.11 (old)

## `-windows` jar (DirectML, no setup)

Download [`terrain-diffusion-mc-2.2.0-windows+1.21.11.jar`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/terrain-diffusion-mc-2.2.0-windows%2B1.21.11.jar) and put it in your `mods` folder.

## `-cuda` jar (NVIDIA, GTX 1070 / 10-series compatible, Windows only)

Download it from the GitHub Release:
**[terrain-diffusion-mc-2.2.0-cuda+1.21.11.jar](https://github.com/RyanMichalak9808/terrain-diffusion-mc/releases/download/v1.0/terrain-diffusion-mc-2.2.0-cuda%2B1.21.11.jar)** ([release page](https://github.com/RyanMichalak9808/terrain-diffusion-mc/releases/tag/v1.0)), then put it in your `mods` folder.

Alternative: the jar is also stored in this folder split into two parts (GitHub's 100 MB file limit). Download [`get-cuda-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/get-cuda-jar.bat) and double-click it to download, join and verify them.

Requires **CUDA 12.x** and **cuDNN 8.9.7** on PATH. See [`CUDA_INSTALL.md`](../CUDA_INSTALL.md).

This build uses ONNX Runtime 1.18.0 with its Linux and debug-symbol files removed to save space, so it only works on Windows.
SHA-256 of the joined jar: `87ad50922c278587d1253c1e6899d645b3b475d2a4c922e21a3e0a6313894309`
