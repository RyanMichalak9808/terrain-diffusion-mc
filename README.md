# Terrain Diffusion Fabric Mod [[Modrinth]](https://modrinth.com/mod/terrain-diffusion)

#### UPDATE: The research behind this mod has been accepted to SIGGRAPH 2026, the world's premier graphics conference! That means the research was officially peer reviewed and recognized as a significant contribution to the field. Enjoy the mod!

This is a Minecraft Fabric mod integrating [Terrain Diffusion](https://github.com/xandergos/terrain-diffusion).

## Downloads for this fork (GTX 1070 / GTX 10-series compatible)

This fork's CUDA build uses ONNX Runtime 1.18.0 (CUDA 12 + cuDNN 8), so it works on older NVIDIA cards such as the GTX 1070. Both jars are for Minecraft 1.21.11, mod version 2.2.0.

| Build | Download | Setup |
|-------|----------|-------|
| **Windows** (DirectML, any modern GPU) | [terrain-diffusion-mc-2.2.0-windows+1.21.11.jar](https://github.com/RyanMichalak9808/terrain-diffusion-mc/raw/master/releases/terrain-diffusion-mc-2.2.0-windows%2B1.21.11.jar) | None |
| **CUDA** (NVIDIA, Windows only) | [terrain-diffusion-mc-2.2.0-cuda+1.21.11.jar](https://github.com/RyanMichalak9808/terrain-diffusion-mc/releases/download/v1.0/terrain-diffusion-mc-2.2.0-cuda%2B1.21.11.jar) ([release page](https://github.com/RyanMichalak9808/terrain-diffusion-mc/releases/tag/v1.0)) | CUDA 12.x + **cuDNN 8.9.7**, see [CUDA_INSTALL.md](CUDA_INSTALL.md) |

Put the jar in your Minecraft `mods/` folder. More details in [`releases/`](releases/).

### ✅ Tested: GTX 1070 + CUDA build

The `-cuda` jar has been tested and works on a **GTX 1070** (Windows, NVIDIA driver 581.42). Chunky pre-generation at radius 500 took about 30–60 seconds. Setup that worked:

1. **CUDA 12.9**: in the installer choose *Custom*, select only **CUDA → Runtime** (with everything under it), and uncheck everything else, including the driver components.
2. **cuDNN 8.9.7 for CUDA 12.x** (Windows zip from the [cuDNN archive](https://developer.nvidia.com/rdp/cudnn-archive)). Copy the DLLs from its `bin` folder into `C:\Program Files\NVIDIA GPU Computing Toolkit\CUDA\v12.9\bin`. cuDNN 9 alone does **not** work with this build.
3. Make sure `C:\Program Files\NVIDIA GPU Computing Toolkit\CUDA\v12.9\bin` is on your PATH, then restart your PC.

To check that everything is found, run this in PowerShell. All lines should print `OK`:

```powershell
foreach ($d in 'cudart64_12.dll','cublas64_12.dll','cublasLt64_12.dll','cufft64_11.dll','cudnn64_8.dll','cudnn_ops_infer64_8.dll','cudnn_cnn_infer64_8.dll') { $p = (Get-Command $d -ErrorAction SilentlyContinue).Source; if ($p) { "OK       $d  ->  $p" } else { "MISSING  $d" } }
```

If the log shows `LoadLibrary failed with error 126`, one of those files is missing from PATH. If the error names `zlibwapi.dll`, copy `dll_x64\zlibwapi.dll` from [zlib123dllx64.zip](http://www.winimage.com/zLibDll/zlib123dllx64.zip) into the same `bin` folder.

Tip: with 8 GB of VRAM, setting `inference.offload_models=false` in `config/terrain-diffusion-mc.properties` keeps all models on the GPU for faster generation.

## Which version should I use?

Three builds are available on the [Releases](https://github.com/xandergos/terrain-diffusion-mc/releases) page:

**The CPU build is slow unless you are on MacOS.**

| Build                     | Supports                    | Setup required                          |
|---------------------------| --------------------------- | --------------------------------------- |
| **Windows** (recommended) | Windows with any modern GPU | None                                    |
| **CUDA**                  | NVIDIA GPUs                 | [CUDA + cuDNN install](CUDA_INSTALL.md) |
| **CPU**                   | Everything else             | None                                    |

> **Mac users:** the CPU build automatically uses CoreML for hardware acceleration on Apple Silicon. No extra setup is needed.

Use the `-cuda` build only if you are on Linux, or have an NVIDIA GPU and prefer CUDA (may improve performance).

## Supported Minecraft versions

The `master` branch of this fork targets **Minecraft 26.3** (Fabric loader 0.20.1+, Fabric API 0.167.0+26.3) and needs **Java 25**.
The CUDA build still uses ONNX Runtime 1.18.0 with **cuDNN 8.9.7**, unchanged from the 1.21.11 builds.
The old 1.21.11 code is kept on the `cudnn-8.9-backup` branch, and the 1.21.11 jars above are still built from it.

Changes in this fork's 26.3 version (3.0.0):

- Caves: vanilla-style cheese, spaghetti and noodle caves, plus carvers that are lifted to fit the taller terrain, and caves that can reach mountain summits (adapted from [Terrain Diffusion Plus](https://github.com/derekvawdrey/terrain-diffusion-plus)).
- Biomes: the Terrain Diffusion Plus biome catalog (`biome_catalog.json`), so structures such as villages, mansions and monuments find their biomes.
- Fast `/locate`: far searches use a cheap coarse-map estimate instead of generating full tiles.
- Height: world scale 6 now goes up to Y 2031 (the 26.3 maximum) instead of being cut off at 1024.
- `/td-status` shows which inference backend (CUDA, DirectML, CoreML or CPU) is active.
- The `/td-explore` web page only accepts requests from your own computer.

See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for credits.

## Requirements

- Minecraft with [Fabric](https://fabricmc.net/) and the [Fabric API Mod](https://modrinth.com/mod/fabric-api) installed
- Windows with a GPU OR Linux with an NVIDIA GPU is strongly recommended. CPU inference works but is very slow.
- VRAM (GPU RAM) needed: 1.5GB
- RAM needed: 2.5GB (May need to increase Minecraft's RAM allocation)

## Usage

**If using CUDA build:** First see [CUDA_INSTALL.md](CUDA_INSTALL.md).

1. Download the mod jar from [Releases](https://github.com/xandergos/terrain-diffusion-mc/releases) for your Minecraft version and place it in your Minecraft `mods/` folder. Make sure the Minecraft version matches.
2. Launch Minecraft, at least once online to download the models (~2.5GB).
3. Create a world, and select the **Terrain Diffusion** world type. Click **Customize** to set the `World Scale` (see [Per-world settings](#per-world-settings) below).
4. The mod will search for a land spawn point near the world origin automatically. If the area around (0, 0) is entirely ocean, it may take a moment to find land. Use `/td-explore` (see below) to scout the world further.

## Exploring the World

The mod includes a built-in terrain explorer web UI. Run the `/td-explore` command in-game; it will print a clickable link (e.g. `http://localhost:19801`) that opens an interactive map in your browser. Click the map on the left to open a "detailed view". Click the detailed view to get coordinates in the bottom left. You can also filter for certain climates.

Use the explorer to scout continents, mountains, islands, and other interesting terrain before venturing out in Minecraft.

## Configuration

Edit `config/terrain-diffusion-mc.properties` (created automatically on first launch):

```
# Terrain Diffusion MC configuration

# Inference device: "cpu", "gpu", or "auto" (try GPU first then fall back to CPU).
# "gpu" uses DirectML on the -windows build, or CUDA on the -cuda build.
# GPU builds default to "gpu" so startup fails loudly if no GPU is detected.
# CPU build defaults to "auto": uses CoreML on macOS, otherwise CPU.
inference.device=gpu

# Offload inactive models from VRAM between pipeline stages.
# Keeps peak VRAM to ~1.5-2 GB. Set to false if you have ~2.5+ GB free for slightly
# faster generation.
inference.offload_models=true

# Validate SHA-256 for pre-existing files in .minecraft/terrain-diffusion-models.
# Set to false if you want to provide custom models/config files without hash checks.
validate_model=true

# Port for the local terrain explorer web UI (/td-explore).
explorer.port=19801

# Spawn search: coarse-pixel region sizes for finding a land spawn near (0, 0).
# Starts at initial_size x initial_size and expands by 8 each step up to max_size x max_size.
# Each coarse pixel covers a large area (hundreds of blocks), so 16–128 is typically sufficient.
spawn_search.initial_size=16
spawn_search.max_size=128

# CPU threads for the biome classifier. 0 = all logical CPUs except one.
worldgen.worker_threads=0

# Caves (ported from Terrain Diffusion Plus by Derek Vawdrey, MIT).
# Vanilla's noise caves (cheese, spaghetti, noodle, entrances), cut by the
# terrain-diffusion-mc:cave_density density function so they reach the summits.
caves.noise_caves=true
# Move carver altitudes (vanilla caves and canyons, and other mods' carvers) up into the
# taller world so caves fill the mountains instead of a band near bedrock. No effect at scale 1.
caves.lift_carvers=true
# Raise a lifted carver's spawn chance by the factor its range grew, so caves stay as common.
caves.density_compensation=true
# Run every carver band whose authored top is above sea level to the top of the world.
caves.reach_summits=true
```

### Per-world settings

For Terrain Diffusion worlds, click **Customize** in world creation and set:

- `World Scale` (integer `1..6`)

This value is saved with the world save and affects:

- how many real-world meters each block represents (`scale=1` => `30m/block`, `scale=2` => `15m/block`, etc.)
- world max height for newly created worlds (assumes tallest point is 10000 real-world meters)
- 2 is recommended for a good balance of scale and playability. Use 1 for smaller, more compressed worlds.
- Lower values put more stress on the GPU (Terrain Diffusion runs more often), while higher values put more stress on the CPU (larger world height). Most modern GPUs will be bottlenecked by the CPU around scale 2 or 3.

## Common Issues

**A dynamic link library (DLL) initialization routine failed**

This can happen for some older Java versions. Minecraft 26.x requires Java 25 or higher. The [latest Microsoft OpenJDK 25](https://learn.microsoft.com/en-us/java/openjdk/download) version is known to work.

**LoadLibrary failed with error 126** *(CUDA build only)*

This is typically due to an improper CUDA or cuDNN installation. See [CUDA_INSTALL.md](CUDA_INSTALL.md) for troubleshooting steps.

**java.lang.IllegalStateException: Failed to load terrain-diffusion models**

This typically indicates an "out of memory" error (the logs should show this as well).
Terrain Diffusion's models take up about 2.5GB of RAM, so make sure to allocate enough RAM to account for this.

**If your issue is still not resolved, please [raise it here](https://github.com/xandergos/terrain-diffusion-mc/issues/new).**

## Building from Source

An internet connection is required during the build to fetch the pinned model manifest metadata from Hugging Face.

The `-windows` build requires `libs/onnxruntime-dml.jar`, which is provided as part of the repo. See [Building onnxruntime with DirectML](#building-onnxruntime-with-directml) to build from source. 

Build for Windows (DirectML):
```
./gradlew build -PuseDml=true
```

Build for CUDA:
```
./gradlew build -PuseCuda=true
```

Build for CPU (also handles macOS/CoreML automatically):
```
./gradlew build -PuseCpu=true
```

Build all:
```
./gradlew buildAll
```

### Building onnxruntime with DirectML

**Requirements**

- [Windows 10 SDK (10.0.17134.0)](https://developer.microsoft.com/en-us/windows/downloads/sdk-archive/index-legacy) — for Windows 10 version 1803 or newer
- Visual Studio 2017 toolchain — install *Desktop development with C++* from the VS Installer
- Visual Studio 2022 toolchain — same as above
- Python 3.10+: [https://python.org/](https://python.org/)
- CMake 3.28 or higher

Keep both VS toolchains up to date. Full details at the [ONNX Runtime build docs](https://onnxruntime.ai/docs/build/inferencing.html) and the [DirectML EP requirements](https://onnxruntime.ai/docs/execution-providers/DirectML-ExecutionProvider.html#build).

**Steps**

Run all commands from the **Developer Command Prompt for VS 2022**.

```
git clone --recursive https://github.com/Microsoft/onnxruntime.git
cd onnxruntime
.\build.bat --config RelWithDebInfo --build_shared_lib --parallel --compile_no_warning_as_error --skip_submodule_sync --use_dml --build_java --build
```

The built jar appears in `java/build/`. Rename it to `onnxruntime-dml.jar` and place it in `libs/` in this repository.

## Note For Mod Developers

While modifying the AI terrain itself is quite complex, the integration with Minecraft biomes is extremely simple. The model outputs elevation + 4 climate variables, and this is converted to Minecraft biomes with hand-written rules. This is the most immediate way to improve the quality of the terrain and is relatively easy, but takes time to get realistic. The entire biome classifier is [only 250 lines](https://github.com/xandergos/terrain-diffusion-mc/blob/master/src/main/java/com/github/xandergos/terraindiffusionmc/pipeline/BiomeClassifier.java).

The terrain diversity far outpaces the biome diversity and there's a real opportunity to close that gap. I'm hoping someone goes crazy with it.
