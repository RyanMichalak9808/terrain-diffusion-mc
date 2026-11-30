# Third-party notices

This fork includes code adapted from the projects below. Both are MIT licensed, the same license as this mod (see [LICENSE.txt](LICENSE.txt)).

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
