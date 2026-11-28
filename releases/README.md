# Releases

Prebuilt jars for Minecraft 1.21.11 (Fabric), mod version 2.2.0.

## `-windows` jar (DirectML, no setup)

Download [`terrain-diffusion-mc-2.2.0-windows+1.21.11.jar`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/terrain-diffusion-mc-2.2.0-windows%2B1.21.11.jar) and put it in your `mods` folder.

## `-cuda` jar (NVIDIA, GTX 1070 / 10-series compatible, Windows only)

This jar is too big for GitHub (100 MB file limit), so it is split into two parts.

1. Download [`get-cuda-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/get-cuda-jar.bat) (right-click the link → *Save link as…*).
2. Double-click it. It downloads both parts, joins them, and checks the result.
3. Put `terrain-diffusion-mc-2.2.0-cuda+1.21.11.jar` in your `mods` folder.

Requires **CUDA 12.x** and **cuDNN 8.9.7** on PATH. See [`CUDA_INSTALL.md`](../CUDA_INSTALL.md).

This build uses ONNX Runtime 1.18.0 with its Linux and debug-symbol files removed to save space, so it only works on Windows.
SHA-256 of the joined jar: `87ad50922c278587d1253c1e6899d645b3b475d2a4c922e21a3e0a6313894309`
