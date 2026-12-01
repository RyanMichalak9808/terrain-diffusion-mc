# Releases

Each release has its own folder. Inside it, a build that has several files (jar parts plus a download script) gets its own subfolder, such as `3.5.1/cuda/`. A build that is a single jar sits directly in the release folder.

- [`3.5.1/`](3.5.1/): Minecraft 26.3 (current)
- [`2.2.0/`](2.2.0/): Minecraft 1.21.11 (old)

## 3.5.1 for Minecraft 26.3 (current)

Files are in [`3.5.1/`](3.5.1/): the CUDA and CPU builds each have their own subfolder ([`cuda/`](3.5.1/cuda/), [`cpu/`](3.5.1/cpu/)) with their parts and download script, and the single-file Windows jar sits directly in `3.5.1/`. Needs Fabric Loader 0.20.1+, Fabric API and **Java 25**. Each jar is split into parts because GitHub refuses files over 100 MB.

**Windows:** download the script for the jar you want and double-click it. It downloads the parts, joins them and checks the result. The finished jar appears next to the script, ready for your `mods` folder.

| Build | Script | Needs |
|-------|--------|-------|
| **CUDA** (NVIDIA, GTX 1070 / 10-series OK) | [`get-3.5.1-cuda-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.5.1/cuda/get-3.5.1-cuda-jar.bat) (4 parts, 374 MB) | CUDA 12.x + **cuDNN 8.9.7** on PATH, see [`CUDA_INSTALL.md`](../CUDA_INSTALL.md) |
| **Windows** (DirectML, any modern GPU) | [`terrain-diffusion-mc-3.5.1-windows+26.3.jar`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.5.1/terrain-diffusion-mc-3.5.1-windows%2B26.3.jar) (single file, 14 MB, no script needed) | Nothing |
| **CPU** (any machine, slower) | [`get-3.5.1-cpu-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.5.1/cpu/get-3.5.1-cpu-jar.bat) (2 parts, 102 MB) | Nothing |

**Linux/macOS, or if you cloned the repo:** run `3.5.1/join-3.5.1-jars.sh`. It joins whichever parts are present and checks them against [`SHA256SUMS-3.5.1.txt`](3.5.1/SHA256SUMS-3.5.1.txt).

3.5.1 replaces 3.5.0, which could hang world generation at scale 6.

## 2.2.0 for Minecraft 1.21.11 (old)

Files are in [`2.2.0/`](2.2.0/).

## `-windows` jar (DirectML, no setup)

Download [`terrain-diffusion-mc-2.2.0-windows+1.21.11.jar`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/2.2.0/terrain-diffusion-mc-2.2.0-windows%2B1.21.11.jar) and put it in your `mods` folder.

## `-cuda` jar (NVIDIA, GTX 1070 / 10-series compatible, Windows only)

Download it from the GitHub Release:
**[terrain-diffusion-mc-2.2.0-cuda+1.21.11.jar](https://github.com/RyanMichalak9808/terrain-diffusion-mc/releases/download/v1.0/terrain-diffusion-mc-2.2.0-cuda%2B1.21.11.jar)** ([release page](https://github.com/RyanMichalak9808/terrain-diffusion-mc/releases/tag/v1.0)), then put it in your `mods` folder.

Alternative: the jar is also stored in [`2.2.0/cuda/`](2.2.0/cuda/) split into two parts (GitHub's 100 MB file limit). Download [`get-2.2.0-cuda-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/2.2.0/cuda/get-2.2.0-cuda-jar.bat) and double-click it to download, join and verify them.

Requires **CUDA 12.x** and **cuDNN 8.9.7** on PATH. See [`CUDA_INSTALL.md`](../CUDA_INSTALL.md).

This build uses ONNX Runtime 1.18.0 with its Linux and debug-symbol files removed to save space, so it only works on Windows.
SHA-256 of the joined jar: `87ad50922c278587d1253c1e6899d645b3b475d2a4c922e21a3e0a6313894309`
