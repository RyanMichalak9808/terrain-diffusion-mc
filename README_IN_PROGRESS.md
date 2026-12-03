# Terrain Diffusion (TTD)

**AI-powered procedural world generation for Minecraft 26.3.**  
Built on the SIGGRAPH 2026 *InfiniteDiffusion* research by `xandergos`, this edition expands the original surface-only generator into a full-world engine—adding deep **Twinscroll** underground caverns, **Turbine v2** GPU/CPU terrain acceleration, **Overboost** ruins and **Abyssal Vaults**, Distant Horizons cavern LODs, and an in-game **Escape Config Menu** with hardware presets.

## [Hardware Requirements](#hardware-requirements-read-first) • [What's New vs. Original Terrain Diffusion](#whats-new-vs-original-terrain-diffusion) • [Speed Benchmarks](#how-much-faster-is-it) • [Quick Start](#quick-start) • [World Scale](#choosing-a-world-scale) • [In-Game Menu & Presets](#in-game-config-menu--presets) • [Commands](#commands) • [Full Config Reference](#full-configuration-reference)

---

## Hardware Requirements (Read First)

> **1. A Dedicated GPU Is Strongly Recommended**  
> Terrain Diffusion runs neural networks in real time to generate terrain. **Without a dedicated GPU, chunk generation cannot run fast at all.** CPU-only mode works as a fallback (and Turbine v2 makes CPU terrain fill much faster than before), but flying, exploring, or pre-generating worlds without a GPU will still be severely bottlenecked by diffusion inference.

> **2. Allocate More Than 4 GB of RAM (`6 GB – 12 GB` Recommended)**  
> **Do not leave Minecraft at its default 2 GB–4 GB RAM allocation.** Between tall Scale 2–6 worlds, parallel chunk workers, and ~2.5 GB of diffusion model data, 4 GB leaves almost no headroom and can cause heavy garbage-collection stutters or crashes. Set your launcher to **`-Xmx6G` through `-Xmx12G`** (while leaving at least 4–6 GB of free system RAM for Windows/Linux and native GPU buffers).

| Component | Minimum | Recommended | Notes |
| :--- | :--- | :--- | :--- |
| **GPU / VRAM** | Dedicated GPU with **2+ GB VRAM** *(CPU fallback works, very slow)* | **NVIDIA GPU (CUDA)** or **Windows DirectML GPU** with **4–8+ GB VRAM** | `-cuda` build requires CUDA/cuDNN (`CUDA_INSTALL.md`); `-windows` build works out of the box |
| **Minecraft RAM (`-Xmx`)** | **4 GB** *(tight; requires `gameplay` preset)* | **6 GB – 12 GB** | Avoid setting `-Xmx` above ~12 GB on 16–24 GB PCs so native ONNX/CUDA memory isn't starved |
| **Minecraft & Loader** | **Minecraft 26.3** + **Fabric Loader 0.20.1+** | Same + **Fabric API** & **C2ME** | Fabric API is required; C2ME is strongly recommended for multi-threaded chunk speed |
| **Java** | **Java 25** | **Java 25** | Older Java versions fail to initialize native ONNX/CUDA libraries |
| **Storage** | **~3 GB** free | SSD with **5+ GB** free | Models download automatically on your first online launch |

**NOTE:** This build is GTX 10__ Compatible. This was designed with a GTX1070 in mind. Newer cards can also run this but will not be fully efficient (see development plans down below)
**ALSO NOTE:** You can run this mod with no graphics card, however it will be very slow.

---

## What's New vs. Original Terrain Diffusion

If you are coming from the original `xandergos/terrain-diffusion-mc` release, here is everything added in this version:

* **Twinscroll Underground Engine:** Adds massive, multi-level subterranean caverns (**the Underlands**) beneath the diffusion surface world instead of plain vanilla caves.
* **Turbine v1 & Turbine v2 Acceleration:**
  * **Turbine v1** moved cave density generation onto the GPU.
  * **Turbine v2** replaces Minecraft's slow block-by-block `noise fill` and aquifer loops with a vectorized `turbine_v2.onnx` kernel (`uint8` block IDs), O(1) whole-section skips for uniform stone/water/sky sections, direct `PalettedContainer` storage writes, and zero-allocation pinned batch buffers—while automatically falling back to vanilla fill near villages (~6% of chunks) so structures sit cleanly on the ground.
* **Overboost Structures & Abyssal Vaults:** Adds 44 custom Overboost ruin, bridge, temple, and underground structure modules with A* trail routing, plus deep **Abyssal Vault** deepslate halls on cavern floors with full-footprint stability checks, foundations, cleared doorsteps, and configurable spawn rates (`underlands.abyssal_vault_rate`).
* **VRAM Budget & GPU Concurrency Gate:** Adds explicit VRAM caps (`inference.diffusion.vram_limit_mb`, `inference.turbine.vram_limit_mb`, `inference.total_vram_ceiling_mb`) and `inference.gpu_concurrency` so diffusion and Turbine never stack memory spikes on top of shaders or Distant Horizons.
* **Distant Horizons Underlands LOD Carving:** Optional `distant_horizons.include_underlands=true` carves coarse `4×8` cavern air pockets into Distant Horizons LOD rock so deep caverns are not drawn as solid walls past render distance.
* **In-Game Escape Menu, Presets & `/td-config`:** Hit `Esc` → `TTD Config` in singleplayer—or as a multiplayer operator—to switch presets (`Gameplay`, `Pregen`, `Low-VRAM`, `Server`) and live-reload settings without restarting. Includes tab-completed `/td-config` commands for vanilla clients.
* **Live Worldgen & GPU Telemetry:** Logs 60-second `Worldgen summary` and inference diagnostics to `latest.log` (chunks/sec, per-step CPU work vs. wait time, GC pauses, allocation rate in MB/s, and `nvidia-smi` VRAM/load/temp metrics).

---

## How Much Faster Is It?

Vanilla's per-block noise and aquifer loop was previously the #1 CPU bottleneck on tall Terrain Diffusion columns (2,000+ blocks high at Scale 3–6). **Turbine v2** eliminates that bottleneck on both GPU and CPU:

| Pipeline Metric | Before (Vanilla Fill / v1) | Now (Turbine v2) | Improvement |
| :--- | :---: | :---: | :--- |
| **Terrain Fill CPU Time (GPU Kernel)** | `14.9 – 19.2 ms` / chunk | **`~2.0 ms` / chunk** | **7.5× – 9.6× faster** *(up to 89% less CPU time)* |
| **Terrain Fill CPU Time (CPU Kernel)** | `14.9 – 19.2 ms` / chunk | **`~4.0 – 4.1 ms` / chunk** | **3.6× – 4.8× faster** *(79% less CPU time)* |
| **Overall Worldgen CPU per Chunk** | Baseline (100%) | **~67% of baseline** | **~33% faster overall** across all worldgen stages |
| **Pregen Throughput (with C2ME + GPU)** | ~50 – 66 chunks/sec | **200+ chunks/sec** | **3× – 4× higher world pregen speed** |
| **Batch Heap Allocations** | Per-chunk array churn | **0 bytes/batch** *(pinned buffers)* | Eliminates young-gen GC spikes during fast flight/pregen |

---

## Quick Start

1. **Install dependencies:** Install **Fabric Loader 0.20.1+** for **Minecraft 26.3** and place **Fabric API** + the **Terrain Diffusion** `.jar` into your `mods/` folder *(add **C2ME** for best chunk speeds)*.
2. **Allocate RAM:** Set your launcher JVM memory to **`-Xmx6G` – `-Xmx10G`** (more than 4 GB is strongly recommended).
3. **Download models (first launch):** Launch the game once while online. TTD automatically downloads ~2.5 GB of terrain models into `.minecraft/terrain-diffusion-models/`.
4. **Create a world:** Go to **Singleplayer → Create New World → World**, set **World Type** to **Terrain Diffusion**, and click **Customize** to choose your **World Scale** (`2` or `3` is recommended).
5. **Scout your world:** TTD automatically finds dry land near `(0, 0)`. Run `/td-explore` in-game to open the interactive terrain and climate map in your browser.

---

## Choosing a World Scale

Click **Customize** on the **Terrain Diffusion** world type during world creation to pick a **World Scale (`1`–`6`)**. Scale sets how many real-world meters each Minecraft block represents and adjusts maximum world height:

| Scale | Resolution | Max World Height | Best For | Hardware Impact |
| :--- | :---: | :---: | :--- | :--- |
| **`1`** | 30 m / block | Compact | Fast exploration on entry-level GPUs | Higher GPU diffusion rate, lowest CPU column height |
| **`2`** | **15 m / block** | **Standard+ (Recommended)** | **Balanced survival & realistic mountains** | **Best overall balance of scale, detail, and FPS/CPS** |
| **`3`** | **10 m / block** | **Tall (Recommended)** | **Epic peaks & deep Underlands caverns** | Moderate CPU load; great on modern 6+ core CPUs |
| **`4`–`5`** | 6–7.5 m / block | Very Tall | Massive builds & Distant Horizons vistas | High CPU & RAM usage per chunk (`8+ GB` RAM recommended) |
| **`6`** | 5 m / block | **~2,496 blocks tall** | Extreme 1:5 expeditions & massive caverns | Very heavy CPU/RAM load; best pre-generated with `pregen` preset |

> **Important:** World Scale is locked at world creation. Avoid switching `twinscroll.turbine.version` (`1` ↔ `2`) on an existing world to prevent chunk border seams.

---

## In-Game Config Menu & Presets

You do not need to edit config files by hand:

1. Press **`Esc`** in-game and click **`TTD Config`** *(available in singleplayer, and in multiplayer for server operators)*.
2. Choose a **Preset** at the top—modified rows highlight automatically so you can preview changes.
3. Click **Save & Apply** to write `config/terrain-diffusion-mc.properties` and hot-reload GPU/Turbine sessions immediately.

Presets only adjust performance, batching, and VRAM limits—they never overwrite personal world preferences like `underlands.abyssal_vault_rate` or `distant_horizons.include_underlands`.

### Singleplayer / Client Presets
| Preset | Best For | VRAM Ceiling | GPU Concurrency | Batch Size |
| :--- | :--- | :---: | :---: | :---: |
| **`gameplay`** *(Default)* | Everyday play, exploration, and **Iris / Solas shaders** | `3072 MB` | `1` (serialized) | `4` |
| **`pregen`** | Fast background pre-generation (**Chunky** / **Distant Horizons**) | `4608 MB` | `2` (parallel) | `16` |
| **`low-vram`** | 4–6 GB GPUs or heavy shaderpacks needing extra graphics VRAM | `1792 MB` | `1` (serialized) | `2` |
| **`cpu-only`** | Emergency fallback without a GPU *(slow diffusion; uses fast Java v2 fill)* | `0 MB` | `0` (CPU) | `4` |
| **`legacy-v1`** | Continuing older 3.5.x worlds that used vanilla terrain fill | `3072 MB` | `1` | `4` |

### Dedicated Server Presets
Dedicated servers run no client shaders or rendering, so server presets allocate more VRAM for faster multiplayer chunk streaming:

| Preset | Best For | VRAM Ceiling | GPU Concurrency | Batch Size |
| :--- | :--- | :---: | :---: | :---: |
| **`server-live`** *(Server Default)* | Live multiplayer server with a GPU | `6144 MB` | `2` (parallel) | `4` |
| **`server-pregen`** | Dedicated server running Chunky / DH pregen with no players online | `6656 MB` | `2` (parallel) | `16` |
| **`server-cpu`** *(CPU Host Default)* | Headless VPS or dedicated server without a GPU | `0 MB` | `0` (CPU) | `4` |

---

## Commands

All operator commands work from the server console, the Escape GUI, or chat on **100% vanilla clients** (no client mod required for `/td-config`):

| Command | Permission | Description |
| :--- | :---: | :--- |
| `/td-explore` | All players | Launches the local browser map (`http://localhost:19801`) to scout continents, peaks, and climates. |
| `/td-config preset <name>` | Operator | Applies a preset (`gameplay`, `pregen`, `low-vram`, `server-live`, etc.) and reloads live. |
| `/td-config list [prefix]` | Operator | Lists active settings in chat (click any key to edit). |
| `/td-config get <key>` | Operator | Shows the current value, default value, and valid range for a key. |
| `/td-config set <key> <value>` | Operator | Updates a setting, saves `terrain-diffusion-mc.properties`, and reloads automatically. |
| `/td-config reset <key>` | Operator | Resets a setting to its default value and reloads. |
| `/td-reload` | Operator | Reloads `config/terrain-diffusion-mc.properties` and rebuilds Turbine sessions live. |
| `/td-scan` | Operator | Audits generated chunks to verify block, cave, ore, and lava distributions. |

---

## Companion Mods & Tips

* **C2ME:** Strongly recommended. Feeds parallel chunk requests into Turbine v2's batch coalescer to unlock 200+ chunks/sec pregen.
* **Distant Horizons:** Enable `distant_horizons.include_underlands=true` in the Escape menu (or via `/td-config`) so distant LODs carve out underground cavern pockets instead of rendering solid rock walls. *(Requires a new world or deleting existing `DistantHorizons.sqlite` LOD data to update already-cached areas.)*
* **Intercooler:** Works seamlessly for shrinking TTD worlds on disk. Keep Intercooler's hot compression at level `2` during Chunky pregen, and use `coldCompressionLevel=16` with `coldStripLight=true` when compacting tall Scale 5–6 worlds.
* **Shaders (Iris / Sodium):** Use the default **`gameplay`** preset (`inference.gpu_concurrency=1`) so TTD leaves ample GPU compute and VRAM headroom for shaders.

---

## Full Configuration Reference

Settings are stored in `config/terrain-diffusion-mc.properties` and can be edited live via the Escape menu or `/td-config`.

<details>
<summary><strong>Click to expand all configuration keys</strong></summary>

### Inference & VRAM Budget
| Key | Default | Values / Range | Description |
| :--- | :---: | :---: | :--- |
| `inference.device` | `auto` | `auto`, `gpu`, `cpu` | Inference backend (`auto` uses CUDA/DirectML when available, else CPU). |
| `inference.offload_models` | `true` | `true` / `false` | Unloads inactive diffusion stages between passes to save VRAM (`false` is faster when VRAM is plentiful). |
| `inference.diffusion.vram_limit_mb` | `1536` | `0` – `16384` | Reserved VRAM budget (MB) for the terrain diffusion models. |
| `inference.turbine.vram_limit_mb` | `1024` | `0` – `16384` | Hard CUDA `gpu_mem_limit` (MB) for Turbine and Overboost sessions. |
| `inference.total_vram_ceiling_mb` | `3072` | `0` – `24576` | Combined VRAM cap (MB); automatically scales down diffusion/turbine caps if their sum exceeds this ceiling. |
| `inference.gpu_concurrency` | `1` | `0`, `1`, `2` | `1` = only one GPU model runs at a time (shader-safe); `2` = concurrent diffusion + turbine (best for pregen/servers); `0` = ungated. |
| `inference.cuda.cudnn_conv_algo_search` | `HEURISTIC` | `HEURISTIC`, `EXHAUSTIVE`, `DEFAULT` | cuDNN convolution algorithm strategy for Turbine sessions. |
| `inference.cuda.arena_extend_strategy` | `kSameAsRequested` | `kSameAsRequested`, `kNextPowerOfTwo` | ONNX Runtime CUDA allocator growth behavior. |
| `inference.cuda.enable_cuda_graph` | `false` | `true` / `false` | Experimental CUDA graph replay toggle (off by default on ORT 1.18). |

### Turbine Terrain Engine
| Key | Default | Values / Range | Description |
| :--- | :---: | :---: | :--- |
| `twinscroll.turbine.version` | `2` | `1`, `2` | `2` = fast vectorized Turbine v2 fill; `1` = legacy 3.5.x vanilla fill. |
| `twinscroll.turbine.v2_kernel` | `auto` | `auto`, `gpu`, `onnx-cpu`, `java` | Execution kernel for Turbine v2 block/section generation. |
| `twinscroll.turbine.v2_batch` | `4` | `1` – `32` | Chunks per GPU batch (`4` for low-latency gameplay, `8`–`16` for headless pregen). |
| `twinscroll.turbine.v2_window_us` | `1000` | `100` – `20000` | Microseconds to wait for C2ME worker threads to fill a batch before dispatching. |

### Structures & Distant Horizons
| Key | Default | Values / Range | Description |
| :--- | :---: | :---: | :--- |
| `underlands.abyssal_vault_rate` | `1.0` | `0.0` – `20.0` | Spawn attempt multiplier for Abyssal Vaults (`1.0` ≈ 1 try per 56 Underlands chunks; `0` disables). |
| `distant_horizons.include_underlands` | `false` | `true` / `false` | Carves coarse `4×8` cavern air pockets into Distant Horizons LOD rock. |

### Telemetry & Diagnostics
| Key | Default | Values / Range | Description |
| :--- | :---: | :---: | :--- |
| `telemetry.enabled` | `true` | `true` / `false` | Logs periodic inference and worldgen performance summaries to `latest.log`. |
| `telemetry.summary_seconds` | `60` | `5` – `600` | Interval (seconds) between `Worldgen summary` log lines during active generation. |
| `telemetry.summary_tiles` | `100` | `10` – `5000` | Tile interval for inference telemetry summaries. |
| `telemetry.gpu_query` | `true` | `true` / `false` | Queries NVIDIA VRAM, load, temperature, and power via `nvidia-smi` (no extra native libraries loaded). |
| `telemetry.slow_chunk_ms` | `3000` | `100` – `30000` | Logs a diagnostic warning identifying work vs. wait bottlenecks if a chunk step exceeds this threshold. |
| `telemetry.gc_pause_warn_ms` | `500` | `50` – `10000` | Logs heap before/after whenever a JVM garbage collection pause exceeds this duration. |
| `telemetry.log_structures` | `true` | `true` / `false` | Logs coordinates to `latest.log` whenever an Abyssal Vault is built. |

</details>

---

## Troubleshooting

* **Chunk generation is extremely slow:** Check `latest.log` to confirm TTD is using your GPU (`inference.device=gpu` or `auto` with CUDA/DirectML active). CPU-only inference is an emergency fallback and cannot generate terrain quickly.
* **`IllegalStateException: Failed to load terrain-diffusion models` / Out of Memory:** Increase Minecraft's RAM allocation above 4 GB (`-Xmx6G` to `-Xmx10G`), while keeping several gigabytes of physical system RAM unallocated for ONNX Runtime's native buffers (~2.5 GB).
* **`A dynamic link library (DLL) initialization routine failed`:** Update your launcher's Java runtime to **Java 25**.
* **`LoadLibrary failed with error 126` (CUDA build):** CUDA or cuDNN libraries are missing from your system `PATH`. Follow [`CUDA_INSTALL.md`](CUDA_INSTALL.md) or use the `-windows` DirectML build.
* **Distant Horizons shows solid rock underground after enabling `include_underlands`:** Delete the world's `DistantHorizons.sqlite` cache (or test on a new world) so DH rebuilds LODs with cavern pockets carved out.

---

## License

* Licensed under the **MIT License** — see [`LICENSE.txt`](LICENSE.txt) for details.

## AI disclaimer
The changes in this fork were made by AI. I used an AI coding assistant (Claude Code) to write the code, models, structures and documentation for Turbocharged Terrain Diffusion 3.x. I guided it, set the goals and decide what goes in. I'm not a professional modder, and most of the code here was written by the AI, not by me.

I don't make any money from this. There are no ads, paid tiers, donations or monetized downloads. It's free, and I'm sharing it because I wanted really good mods to play with and figured others might too.

A few honest notes:

 - Expect bugs. This is a beta, and much of it has only been tested on a cloud server, not in real play. Back up your worlds and report problems.
 - Credit where it's due. The terrain itself comes from `Terrain Diffusion` by **xandergos** (MIT), a real research project accepted to SIGGRAPH 2026. This fork also builds on `terrain-diffusion-plus` by **derekvawdrey** (MIT) and `terrain-diffusion-horizons` by **LMaxRouterCN** (MPL-2.0). See **THIRD_PARTY_NOTICES.md**.
 - No copied assets. Other mods were used only as inspiration. Structures, models and code in this fork are original or come from openly licensed sources that are credited.
 - Not official. This fork isn't affiliated with or endorsed by the original authors or by Mojang/Microsoft.
 - If you're the author of something referenced here and want changes, contact me and I'll sort it out.

## Development Plans

I am planning on developing this mod more. However, I will primarily be focusing on maintaining and improving GPU builds. I will at some point in the future split the mod into 2 versions. One for newer graphics cards to utilize newer developments, one for older graphics cards (like the GTX 10__ series) because I have an older graphics card. I will try and help people who are on Apple but I do not have an Apple computer and I don't like Apple's closed garden marketing scheme, so support will be limited.
