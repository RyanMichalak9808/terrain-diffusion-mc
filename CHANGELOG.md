# Changelog: Turbocharged Terrain Diffusion 3.9.0 (beta)

Everything that changed since the 2.2.0 fork for Minecraft 1.21.11.

> **Beta.** Built and tested on a headless CPU-only server. It has not yet been played on a real GPU or with a full client. Please start a **new world**. Do not open 2.2.0 worlds with it.

## Requirements
- Minecraft **26.3**, Fabric Loader **0.20.1+**, Fabric API, **Java 25**
- CUDA build: CUDA 12.x + **cuDNN 8.9.7**, the same as before (GTX 10-series works)
- Server-side: players with an unmodded (vanilla) client can join. The optional client side adds the in-game settings screen
- Optional: Distant Horizons 3.3+; Voxy 0.2.20+ (single player / LAN host); td-vanilla-structures (Vast Structures 1.0.6) for extra structures

## Downloads
In `releases/3.9.0/` on master. Each jar is split into parts because of GitHub's 100 MB limit.
- Windows: run `get-3.9.0-cuda-jar.bat` (NVIDIA) or `get-3.9.0-cpu-jar.bat`, or download the single DirectML `-windows` jar (any modern GPU). It downloads the parts, joins them and checks them.
- Linux/macOS: `join-3.9.0-jars.sh`, then check the jar against `SHA256SUMS-3.9.0.txt`.

## 3.9.0: Compress biomes when you create a world
- **New options on Create World > World > Customize** (Terrain Diffusion world type): **World Scale** (1-6, now a button instead of a text box), **Compress Biomes** (on/off) and **Scrunch Factor** (1-6 in steps of 0.5). The slider follows the recommendation for the chosen scale until you move it; the `R` button puts it back. The screen tells you how much smaller biomes get and warns when you go well past the recommendation.
- **What compression does.** The climate the biome rules read (temperature, seasons, rainfall) and every biome noise field (variants, cherry groves, flower patches, provinces) are read at `position x factor`, so each biome is `factor` times narrower and about `factor²` times as many fit in the same area. **Mountains are not steepened:** elevation, rivers, coasts and slopes still come from the real position, exactly as the world scale makes them. Temperature is moved from the borrowed climate's elevation to the local one (6.5 C per km), so peaks stay snowy and valleys stay warm. The trade-off at high factors is patchiness: biomes stop following the land (a desert patch beside a jungle on the same hillside) and small variant patches turn into specks.
- **Recommended factor per scale:** 1 -> 1.5, 2 -> 3, 3 -> 3.5, 4 -> 4, 5 -> 4.5, 6 -> 5. Measured offline from the coarse map (seed 12345, 8192 x 8192 blocks per run, small variant patches counted as biomes):

  | Scale | Off: blocks between biome changes / biomes per 1024-block square | Recommended: blocks / biomes |
  |---|---|---|
  | 1 | 212 / 8.5 | x1.5 (x2: 157 / 11.5) |
  | 2 | 368 / 5.5 | x3: 202 / 9.1 |
  | 4 | 696 / 3.5 (some squares hold 1 biome) | x4: 292 / 6.2 |
  | 6 | 1005 / 2.8 (some squares hold 1 biome) | x5: 323 / 6.2 |

  Preview maps: `ttd/biome-compression/compression-sheet.png` in the project files.
- **Per world, set once.** The choice is stored in the world save when it is created. Worlds made before 3.9.0 load with compression off and generate exactly as before.
- **Dedicated servers** (vanilla clients welcome): new config keys `worldgen.compress_biomes` (default `false`) and `worldgen.biome_scrunch` (`0` = recommended for the scale) are read only when the server creates a new world; the scale still comes from `level-type`. Both are in the TTD settings menu (World category, marked "new worlds") and `/td-config`. `/td-status` and the log show what the loaded world uses.
- `/td-regions <x> <z> <radius> <stride> x<factor>` previews a factor on the loaded world's coarse map without changing it.
- Spawn search, far `/locate` lookups and the `/td-explore` map all use the compressed biomes.

## 3.8.7: Turbine v3 is the only engine, and the GPU is no longer clogged by cave batches
- **The cave stage no longer computes 65,536 points every time.** Ryan's 3.8.2 Chunky log showed the GPU gate busy 26 of every 30 seconds, and almost all of it was the cave field ("Turbine v1"): every batch ran its full configured size (65,536 points with the Pre-generate preset) even when it held about 2,000 real points, at 37 ms a batch. Chunk threads spent most of their time waiting for it (noise fill 72 ms wall but 16 ms CPU). The graph now takes any point count, and each batch runs only what it holds, rounded up to a power of two. Measured with the same graph on ONNX Runtime CPU and the same 256 chunks: **170 ms per batch before, 10 to 11 ms after**, and the chunks loaded in 81 to 85 s instead of 126 s. On the GPU it should free most of the gate for the terrain model and the block step. Worlds are unchanged (self-test checks the graph against Java at both the largest and the smallest batch size; the same chunks give the same sections).
- **Turbine v1 is retired as a separate engine.** Its math stays (caves, ore lodes and lava rivers come from it), but it is now the first stage of Turbine v3, the cave field, and its graph is `turbine_v3_field.onnx`. `twinscroll.turbine.version` is gone: Turbine v3 is always on, and an old config's 1, 2 or 3 is ignored. Chunks next to villages and other ground-shaping structures still use vanilla's fill automatically. The Java fallback for machines without a GPU is unchanged (`twinscroll.turbine.backend=java`, `twinscroll.turbine.v3_kernel=java`).
- **Distant Horizons tiles let chunk work go first at the GPU gate.** A terrain tile only Distant Horizons asked for now steps aside while any chunk work (cave field, block step, Overboost, tiles real chunks need) is waiting for the GPU. The Worldgen summary's GPU gate part says how often that happened.
- **Live Turbine v3 numbers in the Inference summary** (chunks written, via GPU, with fused materials, vanilla fill) next to the cave field's.
- Looked at and not done: one fused graph for everything (the cave field is cached and shared between neighbouring chunks and by the ore rules, so fusing it would recompute it per chunk); ping-pong batches and off-heap staging pools (Turbine v3 already reuses pinned direct buffers, and with one GPU gate the overlap would save well under a millisecond per batch); ONNX Runtime IoBinding (not in ONNX Runtime's Java API, and it would mean managing GPU memory inside the protected native stack); skipping the first section pack for chunks the material pass repacks (about 0.3 ms per chunk, while the CPU is mostly idle); handling structure chunks (13%) in Turbine v3 (it would have to match vanilla's structure terrain shaping exactly). Moving the tile CPU step (upsampling, biomes) off the inference thread was built and tested, but it changed a few blocks between runs, so it is not in this release.

## 3.8.6: Overboost buildings you can walk through, tidier trails
- **Modules meet at the same height.** Overboost gave every 8x8 module its own floor level to follow the ground, so neighbouring modules often sat a tier (6 blocks) or more apart and walking from one to the next ran into a wall. Floors are now levelled outward from the gatehouse: each module takes the floor of the module you enter it from. Where the ground climbs or falls a tier, a courtyard or terrace becomes a stair; where it climbs more than one tier, the module there gives way to a climbing stair (the sanctum never does), so temples walk up their peak instead of burying half the building.
- **Doorways between modules.** Neighbouring modules that meet at the same floor now get a 2-wide, 3-high doorway cut through both facing walls (ladders and loot containers are left alone). Checked on a test server with a new walk check (`tools/overboost/structure_walk.py`): a cliffside fortress and a mountain temple, 36 of 36 modules reachable on foot from the gate in each.
- **Path wall rails connect.** The cobblestone wall rail on trail retaining walls was placed as lone posts (worldgen doesn't update block shapes), most visible over caves where every edge gets one. They now join up, also across chunk borders.
- **Cobblestone slabs count as path.** The dirt path speed boost now also applies on bottom cobblestone slabs, which trails use on half-block steps, so climbing a trail no longer speeds you up and slows you down every other block.
- **Trail planning off the chunk workers.** A trail's A* search (sometimes 100k+ steps, over a second) ran on a chunk worker at the structure-starts step and stalled it. It now runs on its own low-priority thread, queued at that step, and is normally done before the chunk reaches the feature step. The search itself is unchanged.
- `/td-overboost find all <x> <z> <radius>` lists every site with the reason it did or didn't build.

## 3.8.5: Fewer diamonds, entrances and underground structures
From Ryan's playtest. Only chunks generated after the update change.
- **Ore motherlodes nerfed, diamonds most of all.** A deep motherlode under a big mountain used to be about a third diamond ore, so one deposit could hold tens of thousands of diamonds. Deposits keep their size and their calcite/tuff/basalt look, but diamonds and emeralds now come only as small clusters of about 3-8 ores scattered through the deposit, and fewer deep lodes are diamond (the mountain bonus is smaller). Measured offline over a 16x16-chunk area per scale (`gradlew underlandsKernelCheck -PuseCpu=true -PkernelMode=ores`): under a big range at scale 4, diamonds went from about 740 per chunk (44,000 in the richest 3x3 chunks) to about 1 per chunk (about 140 in the richest 3x3 chunks). Gold, lapis and redstone are about a third as dense, coal, iron and copper about half, emeralds like diamonds. Raw ore blocks are rarer.
- **Vanilla diamond blobs halved.** With `ores.vanilla_blobs=reduced` (the default) vanilla's small ore blobs keep one in four as before, but diamond blobs now keep one in eight. Terrain Diffusion's deeper worlds fit vanilla's whole diamond height range, so one in four still gave about twice vanilla's diamonds; one in eight is about vanilla's rate (~4 per chunk).
- **In-game check** (CPU test server, scale 3, seed 12345, the 7x7 chunks under the tallest peak within 12,000 blocks of spawn, counted with `/td-scan`): diamonds 1,832 before, 185 now, all of them from vanilla blobs (no motherlode diamonds in that patch). Emeralds 28,179 before, 205 now. Coal, iron, copper, gold and lapis there are almost all vanilla blobs and barely changed.
- **Surface cave entrances: default 0.1** (was 1), so about one per 700 x 700 blocks instead of one every couple of hundred blocks.
- **Underlands structures about 12-14 times rarer.** `underlands.abyssal_vault_rate` default 0.07 (was 1). Overboost's Underlands Ruins: `twinscroll.overboost.underlands_share` default 0.02 (was 0.25). A quarter of Overboost sites stay reserved for the underlands either way, so fewer ruins does not mean more surface buildings.
- **Existing configs are updated once**: a value still at the old default (entrances 1.0, vault rate 1.0, ruin share 0.25, or Showcase's 1.6 and 1.5 while Showcase is active) is moved to the new one, and the log says what changed. Values you set yourself are kept. The config file records this as `config.balance=1`.
- Showcase preset: entrances 0.3, vault rate 0.2, ruin share 0.06. The settings menu shows the new defaults.

## 3.8.4: Terrain models no longer sit on the heap
- **About 1.1 GB less Java heap for the whole session.** Each terrain model (coarse, base, decoder) kept its full file in a byte array on the heap after loading, in every mode, so GPU sessions could be rebuilt from it when `inference.offload_models=true`. With `offload_models=false` (every preset since 3.7.0) and on CPU those bytes were never used again. Now only the file's location is kept, and an offloaded model is reloaded straight from the optimized model file on disk (the same file, so the same model). Measured on the test server after 256 chunks: live byte arrays went from **1,195 MB to 54 MB**. Tiles still build normally with offloading on (44 tile builds, each reloading models from disk).
- How the GPU is set up (CUDA, cuDNN, DirectML, the provider options) is unchanged. `OnnxModel.java` is one of the GPU guardrail files; it was re-locked in `gradle/gpu-guardrail.sha256` with Ryan's approval.

## 3.8.3: Turbine v2 and v3 are one engine
- **One Turbine v3.** The direct terrain writer (3.6.0's "Turbine v2") and the fused material pass (3.8.0's "Turbine v3") are now a single engine, Turbine v3, with one on/off setting. Every Terrain Diffusion chunk gets both: terrain written straight into the chunk (per-block step on the GPU on the CUDA build), then bedrock, ores, deepslate and surface blocks worked out on the same block array. The worlds it makes are unchanged (re-checked block by block against vanilla's material pass: 544 chunks, 0 differences).
- `twinscroll.turbine.version` is now **3** (Turbine v3) or **1** (vanilla fill). An old config that says 2 is read as 3, so the separate "fill only" mode is gone.
- Renamed keys: `twinscroll.turbine.v2_kernel`, `v2_batch` and `v2_window_us` are now `twinscroll.turbine.v3_kernel`, `v3_batch` and `v3_window_us`. Old configs keep working (the old names are still read, and saving from the settings menu comments them out). The graph is now called `turbine_v3.onnx` in the log.
- The settings menu and all presets show the single engine; the Worldgen summary has one "Turbine v3" part with both the direct-write and the fused-material counts.

## 3.8.2: Less heap during generation
Measured on a test server: the same 256 chunks at scale 3, tiles already built, then a heap dump.
- **Fixed a memory leak in the Java cave kernel.** Each worldgen thread kept a pool of scratch arrays keyed by the exact number of points it was asked for, and never let go of any. Every new point count added another set, so the pool only grew: after one 256-chunk run it held about **550 MB** of float/long arrays that the GC could never free, and it keeps growing over a long pregen. The pool now rounds sizes up to powers of two and holds at most 8 MB per thread. After the same run those arrays take about 45 MB in total (mostly the terrain tile cache, which is meant to be there). This path runs on GPU setups too: small cave batches below the GPU threshold, cave entrances and vault placement always use the Java kernel. The kernel self-test (`gradlew underlandsKernelCheck`) is still bit-identical to the ONNX graph, now including uneven batch sizes that reuse longer arrays.
- **Fewer copies when sections are written.** Turbine v2 (cave/terrain sections) and Turbine v3 (materials) built each section through Minecraft's `PalettedContainer.unpack`, which copies the packed data twice more. They now hand their packed array straight to the section. Same blocks: the deep (Turbine) sections of the test chunks are byte-identical before and after; the only differences are near-surface feature sections, and an unchanged control run differs from itself in the same places by the same amount.
- **Allocation:** worker threads went from 3.74 to 3.22 GB for the run (about 14% less), total from 17.3 to 15.1 MB per chunk (94 to 84 MB/s). Chunk speed is unchanged on CPU (5.4 to 5.5 chunks/s); the gain is a heap that stays smaller and fewer, shorter GCs on long pregens.
- Looked at and left alone: there is no unbounded queue between worldgen threads and the GPU (every tile and Turbine request blocks its thread, so at most one per thread is in flight); uniform sections already use single-value palettes (sharing one container between chunks would corrupt worlds, since containers are written in place later); the 44 Overboost templates are held by Minecraft's template manager as parsed blocks (about 33,000 blocks, around 2 MB), not as NBT trees; off-heap buffers for the inference thread would save little (it allocates about 5% of the total).
- **Not changed, needs your OK:** the terrain models' bytes (about 1.1 GB) stay on the Java heap for the whole session, even with `inference.offload_models=false` where they are never used again. Fixing that means editing the guarded `OnnxModel.java`. (Done in 3.8.4.)

## 3.8.1: Modular Abyssal Vaults
- **Every Abyssal Vault is different now.** Until 3.8.0 every vault was the same hard-coded building (a 13x13 hall, two wings and a treasury); Overboost never touched them. Now Overboost's vault assembler grows each vault from modules over the cavern floor that is actually open there, so its size and shape follow the cave: from 4 cells in a small pocket up to 24 cells (about 37x37 blocks) on a wide floor.
  - **32 underground modules.** Halls (2x2 cells): great hall, flooded hall, mushroom grove, throne room, collapsed hall, chapter house. Long rooms (1x2): gallery, library, crypt, forge, barracks, prison, ore store, aqueduct. Rooms: treasury, shrine, ossuary, well, cistern, geode nook, storeroom, alchemy room, watchtower, crossing, rotunda, sculk nook, lantern room, map room. Corridors: plain, colonnade, chasm bridge over a pit, ruined passage. A vault avoids repeating a room.
  - **8 palettes:** abyssal deepslate, basalt forge, tuff waterworks (oxidized copper), calcite geode, mud catacomb, amber halls (resin bricks), mossy undercroft, dripstone shrine. Deeper vaults lean toward the darker ones. **3 gate styles:** arch with lanterns, portcullis, light pylons.
  - Same rules as the surface blueprints: one gate facing out, every room reachable from it, loops between some rooms, and the treasure (the same two ancient-city chests as before) in the room farthest from the gate.
  - Kept from 3.5.4: every cell needs ground close below and open cavern above, foundations run down to the ground, the doorstep is paved and cleared. New: no vault opens next to lava or water (a test vault had lava pour in through its doorstep), the ground just past the doorstep must be within a jump, so the gate is never stranded on a ledge, and vaults start only in every third chunk along x and z so two can never overlap. The overall number of vaults per `underlands.abyssal_vault_rate` is unchanged, but vault spots in existing seeds move.
  - Checked on a CPU test server in three fresh worlds (seeds 424242 and 9001, about 150 vaults at rate 20): a walk test from each gate reached both treasure chests in every vault. Vault building costs about 0.5 ms per chunk on average.
  - Operator tools: `/td-vault plan <seed>`, `/td-vault build <x> <y> <z> <seed>`, `/td-vault dump <x> <y> <z> <name>`; offline renders with `tools/overboost/vault_render.py`, walk test with `tools/overboost/vault_walk.py`. Each vault built is logged with its palette, modules and gate position.

## 3.8.0: Turbine v3, the fused material pass
- **Surface blocks, deepslate, ores and bedrock no longer rewrite the chunk block by block.** After the terrain step, Minecraft's "materials" pass walks every column from the surface down to bedrock, reading each block back out of the chunk and writing deepslate, ores, dirt, grass, sand and so on one at a time. Profiling showed that reading and writing was about three quarters of that step; the rules themselves were the small part. Turbine v3 runs the same pass on the block array Turbine v2 already holds in memory, calls the same rules with the same inputs in the same order, then packs each changed section into Minecraft's storage once. Measured on the same 256 chunks at scale 3: **materials went from 7.5 to 4.6 ms of CPU per chunk**.
  - Same world as 3.6.0/3.7.0: `twinscroll.turbine.v3_verify=true` runs vanilla's pass as well and compares every block and heightmap. On the test server 544 chunks were checked with 0 differences. Leave it off for play; it is slower than both.
  - `twinscroll.turbine.version` is now 3 by default (Turbine v2 plus the fused materials). 2 = 3.6.0 behaviour, 1 = vanilla fill. Switching between 2 and 3 never leaves seams.
  - The rules stay on the CPU. They use Minecraft's own random numbers (the deepslate and bedrock gradients), the ore hash and biome lookups; copying those to the GPU would be a lot of work for the remaining ~4 ms, and any mismatch would show up as wrong blocks.
  - Chunks next to structures (vanilla fill) keep vanilla's material pass, as before.

## 3.7.0: In-game settings menu and presets
- **TTD Settings button in the Escape menu.** In single player (and on a LAN host) it opens a settings screen with every option from `terrain-diffusion-mc.properties`, grouped into 8 categories (GPU & Performance, Turbine, Caves/Underlands/Ores, Biomes & Spawn, Overboost, Distant Horizons & Voxy, Travel, Logging & Tools). On/off and pick-one settings are buttons, numbers are text boxes that turn red when out of range. Hover any setting for what it does, its range, default and when it takes effect. Each label says `(restart)` or `(new chunks)` where that applies; everything else changes right away when you press Save (same path as `/td-reload`). Settings that need a restart are written to the file, but the running game keeps the old value until you restart, so a tile size change can never mix tile sizes in one session.
- **On a server too.** The same screen works on a dedicated server that runs TTD, for players who have TTD installed: operators can change the server's settings from it, other players see them read-only. The button only appears when the world or server runs TTD.
- **`/td-config` for vanilla clients and the console.** A clickable chat menu: `/td-config` lists categories and presets, click a category to see its settings, click ON/OFF or a choice to change it, click a number to edit it. Also `/td-config set <key> <value>`, `/td-config reset <key>|all` and `/td-config preset <name>|auto`. Operators only (and the owner of a single-player world). Vanilla 26.x asks you to confirm clicked operator commands; that prompt is the game's, not TTD's.
- **Quick presets.** Single player: **Pre-generate** (Chunky: big batches, two GPU runs at once, LOD bridges off), **Gameplay** (balanced, one GPU run at a time so shaders have room, quiet logs) and **Showcase** (Gameplay plus more cave entrances and vaults, underlands in DH LODs, wider Voxy radius). Dedicated servers: **Server: Live** (players online: 4-chunk Turbine batches for low latency, terrain model and Turbine may overlap, VRAM caps 2.5 GB + 2 GB under a 6 GB ceiling), **Server: Pregen** (Chunky or `/dh pregen` with nobody online: 16-chunk batches, or 8 when the heap is under 6 GB, 2.5 ms batch window, 3 GB + 2.5 GB under 6.5 GB) and **Server: No GPU** (Java Turbine v2 kernel, Java Turbine, CPU Overboost, no GPU gate). The VRAM ceilings leave about 1.3 to 1.8 GB of an 8 GB card for the driver and cuDNN workspaces. Live and Pregen only change settings that apply at once, so ops can switch between them with `/td-config preset server-pregen` before a pregen and back after, without a restart. Every preset keeps `inference.offload_models=false` on GPU (all three terrain models stay in VRAM; on 8 GB cards this avoids a 1 GB reload on every stage switch).
- **Automatic first-boot preset.** A fresh install (no config file yet) starts on Server: Live (dedicated server, CUDA or DirectML jar), Server: No GPU (dedicated server, CPU jar) or Gameplay (single player). Existing configs are not touched; the log says which preset is active, and `/td-config preset auto` picks the detected one at any time. The last preset applied is saved as `preset.active` (`custom` after a hand edit).
- Saving from the menu keeps the config file's comments and layout: only the changed lines are rewritten, and a renamed key's old name is commented out so it cannot override the new one.

## 3.6.0: Turbine v2, vault rate, detailed worldgen logging
- **Turbine v2: chunk terrain is written directly instead of block by block.** Profiling on a test server showed the caves themselves (Turbine v1 on the GPU) were only about 2% of chunk CPU time. The real cost was vanilla's "noise fill", which runs its general density and aquifer code for every block of a 2,000+ block tall column and then places stone one block at a time. Turbine v2 keeps the same caves and does the rest itself: a new `turbine_v2.onnx` graph (FP32 math, uint8 block ids out) decides stone, air, water or lava for every block up to the highest surface in the chunk, plus per-section "all one block" flags, block counts and heightmaps. Whole sections of stone or water are then set in one step, mixed ones are packed straight into Minecraft's storage, and sky sections are never touched. Measured on the same 256 chunks at scale 3: the terrain step went from **14.9 ms to 4.1 ms of CPU per chunk** on a CPU-only server (about 2 ms with the per-block step on the GPU), roughly a third less CPU per chunk overall. Caves, ores, surface blocks, entrances and vaults come out the same (checked with `/td-scan`: same cave air, ores and lava to within run-to-run noise).
  - Differences you might notice: caves are dry. Vanilla's small underground water pockets ("aquifers") are not reproduced, since they were most of the cost; the open sea, lava near the world floor and the underlands lava rivers are unchanged. Chunks next to villages and other structures that flatten the ground keep the vanilla fill, so they still sit correctly (about 6% of chunks).
  - On the CUDA build the per-block step runs on the GPU in batches of 4 chunks, with reused ("pinned") output buffers so each batch allocates nothing on the Java heap. At world load it is checked against the Java version and only used if every block matches. Without a GPU the identical Java version runs.
  - `twinscroll.turbine.version=1` turns it off (vanilla fill, like 3.5.4). Switching on an existing world can leave small seams where old and new chunks meet; new worlds are best. Other keys: `twinscroll.turbine.v2_kernel` (auto, gpu, onnx-cpu, java), `twinscroll.turbine.v2_batch` (4; 8 or 16 for headless pre-generation), `twinscroll.turbine.v2_window_us`.
- **VRAM budget and GPU gate.** New keys `inference.diffusion.vram_limit_mb` (1536), `inference.turbine.vram_limit_mb` (1024) and `inference.total_vram_ceiling_mb` (3072): if the first two add up to more than the ceiling, both are scaled down. The Turbine cap is applied to the Turbine and Overboost GPU sessions as CUDA `gpu_mem_limit`, with `cudnn_conv_algo_search=HEURISTIC` and `arena_extend_strategy=kSameAsRequested` (`inference.cuda.*`). The terrain model's own sessions are created by the protected cuDNN 8.9.7 loader, which is not changed, so its cap is reserved but not enforced. `inference.gpu_concurrency=1` lets only one GPU model run at a time (terrain model or Turbine), so their working memory never stacks on top of shaders and Distant Horizons; 2 suits headless pre-generation, 0 turns the gate off. `inference.cuda.enable_cuda_graph` exists but is off: ONNX Runtime 1.18's Java API cannot keep inputs on the GPU, which CUDA graphs require, so it falls back to normal launches if turned on.
- **`/td-reload`** (operators) re-reads the config file and rebuilds the Turbine sessions and their buffers, so VRAM caps, the gate and Turbine settings change without a restart.
- **Abyssal Vault rate:** `underlands.abyssal_vault_rate` (1.0 = about one try per 56 underlands chunks, 0 = none, up to 20). Each try still needs a flat, open cavern floor, so not every try builds a vault. At 1.0 existing seeds keep the same vault spots.
- **Much more detail in `latest.log`.** Next to the inference summary there is now a "Worldgen summary" every 60 s while chunks generate: chunks per second; for each step (biomes, noise fill or Turbine v2, materials, carvers, features, vaults) the average time per chunk, how much of it was real CPU work, and the worst chunk; Turbine v1 and v2 batches and any Java fallback; GPU gate waits; vault tries vs vaults built; and memory: heap used, heap still in use after the last full garbage collection, collections and share of time spent in GC, allocation rate in MB/s, off-heap buffers and thread count. Warnings name the likely cause and a fix: a chunk step slower than `telemetry.slow_chunk_ms` (3000) says whether it was working or waiting (and for what), any GC pause over `telemetry.gc_pause_warn_ms` (500) shows the heap before and after, a heap that is over 85% full even after GC, GC taking over 15% of the time, and Turbine running on the CPU. Each vault built is logged with its position (`telemetry.log_structures`).

## 3.5.4: Playtest fixes and telemetry
- **Overboost buildings now actually generate.** All 44 module templates were saved with the 26.3 data version, which 26.3 loads as an empty template. So castles, temples, bridges and underground ruins placed nothing: only their A* trail and leveled pad appeared, and `/locate` pointed at an empty spot. The templates are now marked as 1.21.11 data and the game upgrades them on load. Checked in-world: an underlands ruin now builds on its cavern floor with its foundations.
- **Abyssal Vaults (the deepslate halls on cavern floors) no longer float or end up buried.** The site check used to look at one column; a vault could hang over a drop on 24-block pillars or sit inside the cavern wall with its door sealed. Now the whole footprint must be flat (ground within 10 blocks below, 2 above) and open, several spots and every floor of the column are tried, foundations run all the way down, and the entrance gets a cleared, paved doorstep. Checked on 5 vaults: solid underneath, open approach.
- **Inference telemetry in `latest.log`.** Each "finished generating region" line now ends with its time, split into model time per model (base, decoder, coarse) and CPU time, plus time spent queued. Every 60 s (or 100 tiles) while terrain is generated, a summary line shows region-cache hits, tiles rebuilt from already computed windows vs fresh inference, model time per window, model switches caused by `inference.offload_models=true`, queue and chunk-worker wait times, Turbine cave totals, heap, and on NVIDIA cards VRAM used/free, GPU load, temperature and power (read from `nvidia-smi`, nothing native loaded; also logged once after the models load). Settings: `telemetry.enabled`, `telemetry.summary_seconds`, `telemetry.summary_tiles`, `telemetry.gpu_query`.
- **Optional underlands caverns in Distant Horizons LODs:** `distant_horizons.include_underlands=true` (off by default) cuts coarse cavern air (4 blocks across, 8 down) into the LOD rock, so the deep caverns are not drawn as solid walls past render distance. DH keeps LODs it already built, so use a new world or clear DH's data to see it on covered terrain.

## 3.5.3: Surface cave entrances
- Caves now have real ways in from the surface. About one in three 128x128 block areas of dry land gets one of:
  - **Sloped tunnel:** a wide mouth on a hillside that runs uphill into the rock at 25 to 35 degrees (about 9 blocks across at scale 2, 12 at scale 6).
  - **Sinkhole:** a funnel-shaped pit that narrows into a slightly leaning shaft.
  - **Ravine mouth:** a short, V-shaped slot open to the sky, deepest in the middle and tapering out at both ends.
- Each entrance is aimed at the first real cave below it, so it usually joins the cave system; if there is none in reach it ends in a small chamber. The same seed always gives the same entrances.
- No entrances on beaches, under rivers or under the sea, so water never drains into them. Deep entrances below sea level can meet flooded cave pockets, like other caves.
- New setting `caves.entrances` (1 default, 0 off, up to 2.5). Only new chunks are affected.
- New operator command `/td-entrances <x> <z> <radius> [render]` lists nearby entrances and can render a section and a top-down map of each to `ttd-slices/`.
- The entrances are a separate Java step after Turbine. The Turbine GPU kernel is unchanged and still bit-identical to the Java fallback.

## 3.5.2: Voxy support
- Optional bridge: with Voxy installed in single player (or as a LAN host), TTD fills Voxy's far LODs straight from the terrain model around each player, out to 128 chunks by default. Surface only (no caves, trees or structures); chunks Voxy already holds are never overwritten, and real chunks replace the LODs as you get close.
- Voxy is client-only, so a dedicated server cannot feed it (vanilla clients are unaffected).
- Settings: `voxy.enabled`, `voxy.threads`, `voxy.radius`. Commands: `/td-voxy status | replan | render`.

## 3.5.1: Scale 6 fix
- Fixed: scale 6 worlds could hang chunk generation within a minute of exploring new terrain ("Requested chunk unavailable during world generation"). Underlands cave cells are back to 8 blocks tall.

## 3.5.0: Overboost mega-structures
- Four new large structures, each made of 20 to 40+ pieces laid out by a small built-in AI model (`overboost_v1.onnx`, 7 MB):
  - **Cliffside Winter Fortress** on sheer cliff edges
  - **High-Peak Mountain Temple** on prominent summits
  - **Massive Valley Bridge** across deep valleys (with a valley-span detector)
  - **Underlands Ruin**, a decayed compound in the deep caverns
- The same seed always gives the same structures. 44 original building pieces are included.
- Stone foundations extend down to solid ground, so nothing floats over cliffs or gorges.
- **Switchback trails:** surface structures get a dirt-path trail 150 to 400 blocks long down to a trailhead. It is routed by slope-limited pathfinding with hairpin turns, cut-and-fill, retaining walls and railings. This runs on the CPU only.
- Runs on the GPU through TwinScroll, about 5 ms per structure on the CPU. A self-check at load falls back to the CPU if the GPU result disagrees.
- New command: `/td-overboost` (status, find, site, trail).
- Settings: `twinscroll.overboost.*` (enabled, backend, min_modules, trail grade, slope and turn penalties)

## 3.4.0: Distant Horizons support
- Optional bridge: Distant Horizons builds far-away LODs directly from TD's terrain data. A CPU test pregenerated about 4x faster.
- Settings: `distant_horizons.enabled`, `distant_horizons.threads`
- TTD's GPU models now share one manager, **TwinScroll** (`twinscroll.*` settings). The cave model was renamed **Turbine**. Old `underlands.*` settings still work.

## 3.3.0: Regions and travel
- **Provinces:** Wildwood (wetter), Heartland and Highlands (colder) span about 9,000 blocks each, shift the climate and change which biomes are common.
- **Scale-aware biomes:** the biome layout is the same at every scale, and larger scales zoom in on it.
- Dirt paths give +30% walking speed, mounts included. Minecarts reach up to 24 blocks/s on straight, level track with a player riding.
- `/td-explore` map: biome layer, heatmaps, legend, hover readout and a copyable `/tp` command.
- Fixed: a race at world load that sometimes made the session use seed 0.

## 3.1.0 to 3.2.0: Underlands and caves
- **Underlands:** a deep layer below the normal world whose floor sinks lower at bigger scales (min Y = -64 - 80 × (scale - 1)). It has huge caverns, ore motherlodes, vaults and glow lichen. The deep dark becomes an underlands grotto.
- The cave shapes come from a small GPU graph (**Turbine**). On CPU, a Java version gives exactly the same blocks, and the GPU is self-checked against it at world load.
- New cave styles inspired by JJThunder's ideas (clean-room, no copied files). Vanilla cave carvers are off by default (`caves.vanilla_carvers`).
- Fixed deep lava and aquifer flooding that broke deep caverns.
- World presets `terrain_diffusion_scale_N` for dedicated servers

## 3.0.0: Port to Minecraft 26.3
- Ported from 1.21.11 to 26.3 on Java 25 and Fabric Loader 0.20.1
- CUDA build still pinned to ONNX Runtime 1.18.0 + cuDNN 8.9.7. A build check now prevents changes to the GPU setup.
- Terrain height up to Y 2031
- Extra biome catalogue and caves from terrain-diffusion-plus (MIT, credited in THIRD_PARTY_NOTICES.md)
- `/td-status` shows the active backend (CUDA, DirectML, CoreML or CPU)
- `/locate` gives a quick coarse estimate for far-away targets

## Known issues
- Not yet tested on a real GPU: VRAM use, speed and the GPU self-checks still need confirming.
- Structures were checked at scale 2 only. Scales 4 and 6 are untested in-world.
- In 3.5.0 testing, forcing many chunks to generate in one server tick (a test-only command) crashed with the same "Requested chunk unavailable" error, even with Overboost off. It may have been the bug fixed in 3.5.1. This hasn't been re-tested yet.
- First-time `/locate` on CPU can take 30 to 65 seconds.

## Credits
Terrain Diffusion by xandergos. terrain-diffusion-plus by derekvawdrey (MIT). terrain-diffusion-horizons by LMaxRouterCN (MPL-2.0, ported DH bridge files keep their license header).
