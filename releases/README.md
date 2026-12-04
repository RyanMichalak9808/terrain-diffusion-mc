# Releases

Each release has its own folder. Inside it, a build that has several files (jar parts plus a download script) gets its own subfolder, such as `3.5.1/cuda/`. A build that is a single jar sits directly in the release folder.

- [`3.9.0/`](3.9.0/): Minecraft 26.3 (current)
- [`3.8.7/`](3.8.7/): Minecraft 26.3
- [`3.8.6/`](3.8.6/): Minecraft 26.3
- [`3.8.5/`](3.8.5/): Minecraft 26.3
- [`3.8.4/`](3.8.4/): Minecraft 26.3
- [`3.8.3/`](3.8.3/): Minecraft 26.3
- [`3.8.2/`](3.8.2/): Minecraft 26.3
- [`3.8.1/`](3.8.1/): Minecraft 26.3
- [`3.8.0/`](3.8.0/): Minecraft 26.3
- [`3.7.0/`](3.7.0/): Minecraft 26.3
- [`3.6.0/`](3.6.0/): Minecraft 26.3
- [`3.5.4/`](3.5.4/): Minecraft 26.3
- [`3.5.3/`](3.5.3/): Minecraft 26.3
- [`3.5.2/`](3.5.2/): Minecraft 26.3
- [`3.5.1/`](3.5.1/): Minecraft 26.3
- [`2.2.0/`](2.2.0/): Minecraft 1.21.11 (old)

## 3.9.0 for Minecraft 26.3 (current)

Files are in [`3.9.0/`](3.9.0/): the CUDA and CPU builds each have their own subfolder ([`cuda/`](3.9.0/cuda/), [`cpu/`](3.9.0/cpu/)) with their parts and download script, and the single-file Windows jar sits directly in `3.9.0/`. Needs Fabric Loader 0.20.1+, Fabric API and **Java 25**. Each jar is split into parts because GitHub refuses files over 100 MB.

**Windows:** download the script for the jar you want and double-click it. It downloads the parts, joins them and checks the result. The finished jar appears next to the script, ready for your `mods` folder.

| Build | Script | Needs |
|-------|--------|-------|
| **CUDA** (NVIDIA, GTX 1070 / 10-series OK) | [`get-3.9.0-cuda-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.9.0/cuda/get-3.9.0-cuda-jar.bat) (4 parts, 374 MB) | CUDA 12.x + **cuDNN 8.9.7** on PATH, see [`CUDA_INSTALL.md`](../CUDA_INSTALL.md) |
| **Windows** (DirectML, any modern GPU) | [`terrain-diffusion-mc-3.9.0-windows+26.3.jar`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.9.0/terrain-diffusion-mc-3.9.0-windows%2B26.3.jar) (single file, 14 MB, no script needed) | Nothing |
| **CPU** (any machine, slower) | [`get-3.9.0-cpu-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.9.0/cpu/get-3.9.0-cpu-jar.bat) (2 parts, 102 MB) | Nothing |

**Linux/macOS, or if you cloned the repo:** run `3.9.0/join-3.9.0-jars.sh`. It joins whichever parts are present and checks them against [`SHA256SUMS-3.9.0.txt`](3.9.0/SHA256SUMS-3.9.0.txt).

3.9.0: Compress Biomes and Scrunch Factor on the Create World > Customize screen (and `worldgen.compress_biomes` / `worldgen.biome_scrunch` for servers), so more biomes fit in a small area without steeper mountains. Existing worlds are unchanged. See [`CHANGELOG.md`](../CHANGELOG.md).


## 3.8.7 for Minecraft 26.3

See the section above for how to download; the files are in [`3.8.7/`](3.8.7/).

## 3.8.6 for Minecraft 26.3

Files are in [`3.8.6/`](3.8.6/): the CUDA and CPU builds each have their own subfolder ([`cuda/`](3.8.6/cuda/), [`cpu/`](3.8.6/cpu/)) with their parts and download script, and the single-file Windows jar sits directly in `3.8.6/`. Needs Fabric Loader 0.20.1+, Fabric API and **Java 25**. Each jar is split into parts because GitHub refuses files over 100 MB.

**Windows:** download the script for the jar you want and double-click it. It downloads the parts, joins them and checks the result. The finished jar appears next to the script, ready for your `mods` folder.

| Build | Script | Needs |
|-------|--------|-------|
| **CUDA** (NVIDIA, GTX 1070 / 10-series OK) | [`get-3.8.6-cuda-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.8.6/cuda/get-3.8.6-cuda-jar.bat) (4 parts, 374 MB) | CUDA 12.x + **cuDNN 8.9.7** on PATH, see [`CUDA_INSTALL.md`](../CUDA_INSTALL.md) |
| **Windows** (DirectML, any modern GPU) | [`terrain-diffusion-mc-3.8.6-windows+26.3.jar`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.8.6/terrain-diffusion-mc-3.8.6-windows%2B26.3.jar) (single file, 14 MB, no script needed) | Nothing |
| **CPU** (any machine, slower) | [`get-3.8.6-cpu-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.8.6/cpu/get-3.8.6-cpu-jar.bat) (2 parts, 102 MB) | Nothing |

**Linux/macOS, or if you cloned the repo:** run `3.8.6/join-3.8.6-jars.sh`. It joins whichever parts are present and checks them against [`SHA256SUMS-3.8.6.txt`](3.8.6/SHA256SUMS-3.8.6.txt).

3.8.6 makes Overboost buildings walkable: modules meet at the same floor height (stairs where the ground climbs), doorways between neighbours, trail wall rails that connect, the path speed boost on cobblestone slabs too, and trail planning moved off the chunk workers. Includes 3.8.5 (ore and spawn-rate rebalance), 3.8.4 and everything before. See [`CHANGELOG.md`](../CHANGELOG.md).

## 3.8.5 for Minecraft 26.3

Files are in [`3.8.5/`](3.8.5/): the CUDA and CPU builds each have their own subfolder ([`cuda/`](3.8.5/cuda/), [`cpu/`](3.8.5/cpu/)) with their parts and download script, and the single-file Windows jar sits directly in `3.8.5/`. Needs Fabric Loader 0.20.1+, Fabric API and **Java 25**. Each jar is split into parts because GitHub refuses files over 100 MB.

**Windows:** download the script for the jar you want and double-click it. It downloads the parts, joins them and checks the result. The finished jar appears next to the script, ready for your `mods` folder.

| Build | Script | Needs |
|-------|--------|-------|
| **CUDA** (NVIDIA, GTX 1070 / 10-series OK) | [`get-3.8.5-cuda-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.8.5/cuda/get-3.8.5-cuda-jar.bat) (4 parts, 374 MB) | CUDA 12.x + **cuDNN 8.9.7** on PATH, see [`CUDA_INSTALL.md`](../CUDA_INSTALL.md) |
| **Windows** (DirectML, any modern GPU) | [`terrain-diffusion-mc-3.8.5-windows+26.3.jar`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.8.5/terrain-diffusion-mc-3.8.5-windows%2B26.3.jar) (single file, 14 MB, no script needed) | Nothing |
| **CPU** (any machine, slower) | [`get-3.8.5-cpu-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.8.5/cpu/get-3.8.5-cpu-jar.bat) (2 parts, 102 MB) | Nothing |

**Linux/macOS, or if you cloned the repo:** run `3.8.5/join-3.8.5-jars.sh`. It joins whichever parts are present and checks them against [`SHA256SUMS-3.8.5.txt`](3.8.5/SHA256SUMS-3.8.5.txt).

3.8.5 rebalances generation from the playtest: far fewer diamonds (small clusters instead of whole diamond deposits, and half the vanilla diamond blobs), cave entrances at 0.1, Abyssal Vaults and Underlands Ruins about 12-14x rarer. Existing configs still on the old defaults are updated once at startup. Only new chunks change. Includes 3.8.4 (about 1.1 GB less heap) and everything before. See [`CHANGELOG.md`](../CHANGELOG.md).
## 3.8.3 for Minecraft 26.3

Files are in [`3.8.3/`](3.8.3/): the CUDA and CPU builds each have their own subfolder ([`cuda/`](3.8.3/cuda/), [`cpu/`](3.8.3/cpu/)) with their parts and download script, and the single-file Windows jar sits directly in `3.8.3/`. Needs Fabric Loader 0.20.1+, Fabric API and **Java 25**. Each jar is split into parts because GitHub refuses files over 100 MB.

**Windows:** download the script for the jar you want and double-click it. It downloads the parts, joins them and checks the result. The finished jar appears next to the script, ready for your `mods` folder.

| Build | Script | Needs |
|-------|--------|-------|
| **CUDA** (NVIDIA, GTX 1070 / 10-series OK) | [`get-3.8.3-cuda-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.8.3/cuda/get-3.8.3-cuda-jar.bat) (4 parts, 374 MB) | CUDA 12.x + **cuDNN 8.9.7** on PATH, see [`CUDA_INSTALL.md`](../CUDA_INSTALL.md) |
| **Windows** (DirectML, any modern GPU) | [`terrain-diffusion-mc-3.8.3-windows+26.3.jar`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.8.3/terrain-diffusion-mc-3.8.3-windows%2B26.3.jar) (single file, 14 MB, no script needed) | Nothing |
| **CPU** (any machine, slower) | [`get-3.8.3-cpu-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.8.3/cpu/get-3.8.3-cpu-jar.bat) (2 parts, 102 MB) | Nothing |

**Linux/macOS, or if you cloned the repo:** run `3.8.3/join-3.8.3-jars.sh`. It joins whichever parts are present and checks them against [`SHA256SUMS-3.8.3.txt`](3.8.3/SHA256SUMS-3.8.3.txt).

3.8.3 merges Turbine v2 and v3 into one engine, Turbine v3: chunk terrain written directly (GPU on the CUDA build) plus the fused material pass, with one setting (`twinscroll.turbine.version` 3 or 1). Same worlds as 3.8.2; old `v2_*` config keys still work. See [`CHANGELOG.md`](../CHANGELOG.md).

## 3.8.2 for Minecraft 26.3

Files are in [`3.8.2/`](3.8.2/): the CUDA and CPU builds each have their own subfolder ([`cuda/`](3.8.2/cuda/), [`cpu/`](3.8.2/cpu/)) with their parts and download script, and the single-file Windows jar sits directly in `3.8.2/`. Needs Fabric Loader 0.20.1+, Fabric API and **Java 25**. Each jar is split into parts because GitHub refuses files over 100 MB.

**Windows:** download the script for the jar you want and double-click it. It downloads the parts, joins them and checks the result. The finished jar appears next to the script, ready for your `mods` folder.

| Build | Script | Needs |
|-------|--------|-------|
| **CUDA** (NVIDIA, GTX 1070 / 10-series OK) | [`get-3.8.2-cuda-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.8.2/cuda/get-3.8.2-cuda-jar.bat) (4 parts, 374 MB) | CUDA 12.x + **cuDNN 8.9.7** on PATH, see [`CUDA_INSTALL.md`](../CUDA_INSTALL.md) |
| **Windows** (DirectML, any modern GPU) | [`terrain-diffusion-mc-3.8.2-windows+26.3.jar`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.8.2/terrain-diffusion-mc-3.8.2-windows%2B26.3.jar) (single file, 14 MB, no script needed) | Nothing |
| **CPU** (any machine, slower) | [`get-3.8.2-cpu-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.8.2/cpu/get-3.8.2-cpu-jar.bat) (2 parts, 102 MB) | Nothing |

**Linux/macOS, or if you cloned the repo:** run `3.8.2/join-3.8.2-jars.sh`. It joins whichever parts are present and checks them against [`SHA256SUMS-3.8.2.txt`](3.8.2/SHA256SUMS-3.8.2.txt).

3.8.2 cuts heap use during generation: it fixes a leak in the Java cave kernel that kept about 550 MB of scratch arrays per 256 chunks (and grew over a long pregen), and drops two copies per section write, about 14% less allocation on worldgen threads. Same blocks as 3.8.1, so existing worlds are fine. Includes the 3.8.1 modular Abyssal Vaults and everything before. See [`CHANGELOG.md`](../CHANGELOG.md).

## 3.8.0 for Minecraft 26.3

Files are in [`3.8.0/`](3.8.0/): the CUDA and CPU builds each have their own subfolder ([`cuda/`](3.8.0/cuda/), [`cpu/`](3.8.0/cpu/)) with their parts and download script, and the single-file Windows jar sits directly in `3.8.0/`. Needs Fabric Loader 0.20.1+, Fabric API and **Java 25**. Each jar is split into parts because GitHub refuses files over 100 MB.

**Windows:** download the script for the jar you want and double-click it. It downloads the parts, joins them and checks the result. The finished jar appears next to the script, ready for your `mods` folder.

| Build | Script | Needs |
|-------|--------|-------|
| **CUDA** (NVIDIA, GTX 1070 / 10-series OK) | [`get-3.8.0-cuda-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.8.0/cuda/get-3.8.0-cuda-jar.bat) (4 parts, 374 MB) | CUDA 12.x + **cuDNN 8.9.7** on PATH, see [`CUDA_INSTALL.md`](../CUDA_INSTALL.md) |
| **Windows** (DirectML, any modern GPU) | [`terrain-diffusion-mc-3.8.0-windows+26.3.jar`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.8.0/terrain-diffusion-mc-3.8.0-windows%2B26.3.jar) (single file, 14 MB, no script needed) | Nothing |
| **CPU** (any machine, slower) | [`get-3.8.0-cpu-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.8.0/cpu/get-3.8.0-cpu-jar.bat) (2 parts, 102 MB) | Nothing |

**Linux/macOS, or if you cloned the repo:** run `3.8.0/join-3.8.0-jars.sh`. It joins whichever parts are present and checks them against [`SHA256SUMS-3.8.0.txt`](3.8.0/SHA256SUMS-3.8.0.txt).

3.8.0 adds Turbine v3: the material pass (bedrock, ores, deepslate, grass, sand and the other surface blocks) runs on Turbine's block array and packs each section once instead of rewriting the chunk block by block, about 40% less CPU for that step. Same blocks as 3.7.0 (checked block by block against vanilla's pass), so existing 3.6.0/3.7.0 worlds are fine. Also includes the 3.7.0 settings menu and presets. See [`CHANGELOG.md`](../CHANGELOG.md).

## 3.7.0 for Minecraft 26.3

Files are in [`3.7.0/`](3.7.0/): the CUDA and CPU builds each have their own subfolder ([`cuda/`](3.7.0/cuda/), [`cpu/`](3.7.0/cpu/)) with their parts and download script, and the single-file Windows jar sits directly in `3.7.0/`. Needs Fabric Loader 0.20.1+, Fabric API and **Java 25**. Each jar is split into parts because GitHub refuses files over 100 MB.

**Windows:** download the script for the jar you want and double-click it. It downloads the parts, joins them and checks the result. The finished jar appears next to the script, ready for your `mods` folder.

| Build | Script | Needs |
|-------|--------|-------|
| **CUDA** (NVIDIA, GTX 1070 / 10-series OK) | [`get-3.7.0-cuda-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.7.0/cuda/get-3.7.0-cuda-jar.bat) (4 parts, 374 MB) | CUDA 12.x + **cuDNN 8.9.7** on PATH, see [`CUDA_INSTALL.md`](../CUDA_INSTALL.md) |
| **Windows** (DirectML, any modern GPU) | [`terrain-diffusion-mc-3.7.0-windows+26.3.jar`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.7.0/terrain-diffusion-mc-3.7.0-windows%2B26.3.jar) (single file, 14 MB, no script needed) | Nothing |
| **CPU** (any machine, slower) | [`get-3.7.0-cpu-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.7.0/cpu/get-3.7.0-cpu-jar.bat) (2 parts, 102 MB) | Nothing |

**Linux/macOS, or if you cloned the repo:** run `3.7.0/join-3.7.0-jars.sh`. It joins whichever parts are present and checks them against [`SHA256SUMS-3.7.0.txt`](3.7.0/SHA256SUMS-3.7.0.txt).

3.7.0 adds Turbine v2 (chunk terrain written directly instead of vanilla's block-by-block fill: same caves, about a third less CPU per chunk, the per-block step on the GPU on the CUDA build), a VRAM budget and GPU gate, `/td-reload`, an Abyssal Vault rate setting (`underlands.abyssal_vault_rate`) and a detailed "Worldgen summary" with memory and GC warnings in `latest.log`. Caves are now dry (no small underground water pools). Use a new world. See [`CHANGELOG.md`](../CHANGELOG.md).

## 3.6.0 for Minecraft 26.3

Files are in [`3.6.0/`](3.6.0/): the CUDA and CPU builds each have their own subfolder ([`cuda/`](3.6.0/cuda/), [`cpu/`](3.6.0/cpu/)) with their parts and download script, and the single-file Windows jar sits directly in `3.6.0/`. Needs Fabric Loader 0.20.1+, Fabric API and **Java 25**. Each jar is split into parts because GitHub refuses files over 100 MB.

**Windows:** download the script for the jar you want and double-click it. It downloads the parts, joins them and checks the result. The finished jar appears next to the script, ready for your `mods` folder.

| Build | Script | Needs |
|-------|--------|-------|
| **CUDA** (NVIDIA, GTX 1070 / 10-series OK) | [`get-3.6.0-cuda-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.6.0/cuda/get-3.6.0-cuda-jar.bat) (4 parts, 374 MB) | CUDA 12.x + **cuDNN 8.9.7** on PATH, see [`CUDA_INSTALL.md`](../CUDA_INSTALL.md) |
| **Windows** (DirectML, any modern GPU) | [`terrain-diffusion-mc-3.6.0-windows+26.3.jar`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.6.0/terrain-diffusion-mc-3.6.0-windows%2B26.3.jar) (single file, 14 MB, no script needed) | Nothing |
| **CPU** (any machine, slower) | [`get-3.6.0-cpu-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.6.0/cpu/get-3.6.0-cpu-jar.bat) (2 parts, 102 MB) | Nothing |

**Linux/macOS, or if you cloned the repo:** run `3.6.0/join-3.6.0-jars.sh`. It joins whichever parts are present and checks them against [`SHA256SUMS-3.6.0.txt`](3.6.0/SHA256SUMS-3.6.0.txt).

3.6.0 adds Turbine v2 (chunk terrain written directly instead of vanilla's block-by-block fill: same caves, about a third less CPU per chunk, the per-block step on the GPU on the CUDA build), a VRAM budget and GPU gate, `/td-reload`, an Abyssal Vault rate setting (`underlands.abyssal_vault_rate`) and a detailed "Worldgen summary" with memory and GC warnings in `latest.log`. Caves are now dry (no small underground water pools). Use a new world. See [`CHANGELOG.md`](../CHANGELOG.md).

## 3.5.4 for Minecraft 26.3

Files are in [`3.5.4/`](3.5.4/): the CUDA and CPU builds each have their own subfolder ([`cuda/`](3.5.4/cuda/), [`cpu/`](3.5.4/cpu/)) with their parts and download script, and the single-file Windows jar sits directly in `3.5.4/`. Needs Fabric Loader 0.20.1+, Fabric API and **Java 25**. Each jar is split into parts because GitHub refuses files over 100 MB.

**Windows:** download the script for the jar you want and double-click it. It downloads the parts, joins them and checks the result. The finished jar appears next to the script, ready for your `mods` folder.

| Build | Script | Needs |
|-------|--------|-------|
| **CUDA** (NVIDIA, GTX 1070 / 10-series OK) | [`get-3.5.4-cuda-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.5.4/cuda/get-3.5.4-cuda-jar.bat) (4 parts, 374 MB) | CUDA 12.x + **cuDNN 8.9.7** on PATH, see [`CUDA_INSTALL.md`](../CUDA_INSTALL.md) |
| **Windows** (DirectML, any modern GPU) | [`terrain-diffusion-mc-3.5.4-windows+26.3.jar`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.5.4/terrain-diffusion-mc-3.5.4-windows%2B26.3.jar) (single file, 14 MB, no script needed) | Nothing |
| **CPU** (any machine, slower) | [`get-3.5.4-cpu-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.5.4/cpu/get-3.5.4-cpu-jar.bat) (2 parts, 102 MB) | Nothing |

**Linux/macOS, or if you cloned the repo:** run `3.5.4/join-3.5.4-jars.sh`. It joins whichever parts are present and checks them against [`SHA256SUMS-3.5.4.txt`](3.5.4/SHA256SUMS-3.5.4.txt).

3.5.4 fixes Overboost buildings (they never generated before, only their trails), keeps Abyssal Vaults on flat open cavern floor with full foundations, adds inference/GPU telemetry to `latest.log`, and an optional underlands mode for Distant Horizons LODs (`distant_horizons.include_underlands`).

## Older 26.3 builds

- [`3.5.3/`](3.5.3/): adds surface cave entrances. [`get-3.5.3-cuda-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.5.3/cuda/get-3.5.3-cuda-jar.bat), [`get-3.5.3-cpu-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.5.3/cpu/get-3.5.3-cpu-jar.bat), [`SHA256SUMS-3.5.3.txt`](3.5.3/SHA256SUMS-3.5.3.txt).
- [`3.5.2/`](3.5.2/): adds the optional Voxy bridge. Same layout as above: [`get-3.5.2-cuda-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.5.2/cuda/get-3.5.2-cuda-jar.bat), [`get-3.5.2-cpu-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.5.2/cpu/get-3.5.2-cpu-jar.bat), [`terrain-diffusion-mc-3.5.2-windows+26.3.jar`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.5.2/terrain-diffusion-mc-3.5.2-windows%2B26.3.jar), [`SHA256SUMS-3.5.2.txt`](3.5.2/SHA256SUMS-3.5.2.txt).
- [`3.5.1/`](3.5.1/): scale 6 world-gen hang fix. [`get-3.5.1-cuda-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.5.1/cuda/get-3.5.1-cuda-jar.bat), [`get-3.5.1-cpu-jar.bat`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.5.1/cpu/get-3.5.1-cpu-jar.bat), [`terrain-diffusion-mc-3.5.1-windows+26.3.jar`](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/3.5.1/terrain-diffusion-mc-3.5.1-windows%2B26.3.jar), [`SHA256SUMS-3.5.1.txt`](3.5.1/SHA256SUMS-3.5.1.txt).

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
