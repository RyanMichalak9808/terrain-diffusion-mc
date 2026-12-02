# Changelog: Turbocharged Terrain Diffusion 3.5.4 (beta)

Everything that changed since the 2.2.0 fork for Minecraft 1.21.11.

> **Beta.** Built and tested on a headless CPU-only server. It has not yet been played on a real GPU or with a full client. Please start a **new world**. Do not open 2.2.0 worlds with it.

## Requirements
- Minecraft **26.3**, Fabric Loader **0.20.1+**, Fabric API, **Java 25**
- CUDA build: CUDA 12.x + **cuDNN 8.9.7**, the same as before (GTX 10-series works)
- Server-side only: players with an unmodded (vanilla) client can join
- Optional: Distant Horizons 3.3+; Voxy 0.2.20+ (single player / LAN host); td-vanilla-structures (Vast Structures 1.0.5) for extra structures

## Downloads
In `releases/3.5.4/` on master. Each jar is split into parts because of GitHub's 100 MB limit.
- Windows: run `get-3.5.4-cuda-jar.bat` (NVIDIA) or `get-3.5.4-cpu-jar.bat`, or download the single DirectML `-windows` jar (any modern GPU). It downloads the parts, joins them and checks them.
- Linux/macOS: `join-3.5.4-jars.sh`, then check the jar against `SHA256SUMS-3.5.4.txt`.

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
