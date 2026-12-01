# Third-party notices

This fork includes code adapted from the projects below. Terrain Diffusion Plus and the deforce port are MIT licensed, the same license as this mod (see [LICENSE.txt](LICENSE.txt)). Terrain Diffusion Horizons is MPL-2.0; the files ported from it keep that license.

## Terrain Diffusion Plus

https://github.com/derekvawdrey/terrain-diffusion-plus, by Derek Vawdrey and contributors.
License: MIT, Copyright (c) 2025 Alexander Goslin, Terrain Diffusion contributors.

Adapted in this fork (ported from its 1.21.11 code to Minecraft 26.3):

- `biome/*`, `pipeline/BiomeClassifier.java`, `resources/biome_catalog.json`: biome catalog with provinces.
- `world/TerrainDiffusionBiomeSource.java`: catalog-based biome source and underground biomes.
- `world/ScaledAltitude.java`, `world/CarverAltitudeRules.java`, and the idea behind `world/ScaledCarvers.java`: carvers lifted to scaled terrain, `carver_altitudes.json`.
- `worldgen/density_function/cave_density.json`: cave density with summit caves.
- `platform/PlatformPaths.java`, `platform/PlatformMods.java`, `hydrology/HydrologyParallel.java`.
- The surface rules in `worldgen/noise_settings/terrain_diffusion.json`.

## terrain-diffusion-mc (deforce 26.x port)

https://github.com/deforcy/terrain-diffusion-mc_deforce.
License: MIT, Copyright (c) 2025 Alexander Goslin.

Used as the reference for the Minecraft 26.x build setup and API changes.

## Terrain Diffusion Horizons

https://github.com/LMaxRouterCN/terrain-diffusion-horizons, by LMaxRouterCN.
License: Mozilla Public License 2.0 (full text in [licenses/MPL-2.0.txt](licenses/MPL-2.0.txt)).

Ported from its Forge 1.20.1 code to Fabric 26.3 and Distant Horizons 3.3.4. These files are covered by the MPL-2.0 (each carries the MPL header), and their source is available in this repository:

- `compat/dh/TtdLodGenerator.java` (from `dh/TdDhWorldGenerator.java` and `dh/TdLodTranslator.java`)
- `compat/dh/DhHooks.java` (from `dh/DhCompat.java`)
- `compat/dh/LodSurfaceMap.java` (from `dh/TdSurfaceBlockMap.java`)

`compat/dh/DistantHorizonsBridge.java` and `compat/dh/LodExecutor.java` are new and MIT licensed like the rest of the mod. Distant Horizons itself (LGPL-3) is not bundled; the mod only compiles against its API.

## Voxy

`compat/voxy/` is original code (MIT, like the rest of the mod) that calls [Voxy](https://github.com/MCRcortex/voxy)'s ingest API at runtime when Voxy is installed. Voxy is All Rights Reserved; it is not bundled and none of its code or assets are copied. The mod only compiles against it.
