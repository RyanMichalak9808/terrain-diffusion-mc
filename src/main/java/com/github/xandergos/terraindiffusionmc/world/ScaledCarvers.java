package com.github.xandergos.terraindiffusionmc.world;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.carver.WorldCarver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Moves every carver a biome lists up into the scaled world, so that caves authored for a
 * vanilla-height world (surface around y=64-180) reach terrain that is several times taller.
 *
 * <p>Ported from Terrain Diffusion Plus by Derek Vawdrey
 * (https://github.com/derekvawdrey/terrain-diffusion-plus, MIT). In Minecraft 26.3 a carver is a
 * single codec-backed object instead of a carver plus a configuration class, so this version
 * rewrites every carver through its JSON form:</p>
 * <ul>
 *   <li>Every {@code {"absolute": y}} vertical anchor is lifted by {@link ScaledAltitude#worldY}.
 *       {@code above_bottom} and {@code below_top} anchors mean the same in a stretched world and
 *       are left alone.</li>
 *   <li>With {@code caves.reach_summits}, a band whose authored top is above sea level runs to the
 *       top of the world.</li>
 *   <li>With {@code caves.density_compensation}, the spawn chance grows by the factor the band grew,
 *       so caves stay as frequent per vertical slab of world.</li>
 *   <li>Keys a mod declares in {@code carver_altitudes.json} are lifted as plain numbers, and
 *       carvers listed there as {@code excluded} are never touched (see {@link CarverAltitudeRules}).</li>
 * </ul>
 */
public final class ScaledCarvers {
    private static final Logger LOG = LoggerFactory.getLogger("terrain-diffusion-mc");

    private static final int VANILLA_MIN_Y = -64;
    private static final int VANILLA_MAX_Y = 319;

    private static final Map<List<Holder<WorldCarver>>, List<Holder<WorldCarver>>> LIFTED = new ConcurrentHashMap<>();
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();
    private static final Set<String> LOGGED = ConcurrentHashMap.newKeySet();
    private static volatile int liftedScale = -1;
    private static volatile RegistryAccess registries;
    private static volatile int worldMinY = VANILLA_MIN_Y;
    private static volatile int worldMaxY = VANILLA_MAX_Y;

    private ScaledCarvers() {
    }

    /** Remembers the overworld's registries and height. Called when the overworld loads. */
    public static void bindWorld(ServerLevel level) {
        registries = level.registryAccess();
        worldMinY = level.getMinY();
        worldMaxY = level.getMaxY();
        LIFTED.clear();
        WARNED.clear();
        CarverAltitudeRules.reload();
    }

    public static Iterable<Holder<WorldCarver>> lift(Iterable<Holder<WorldCarver>> carvers, int scale) {
        boolean lifting = scale > 1 && TerrainDiffusionConfig.liftCarversToTerrain();
        if (!lifting && !TerrainDiffusionConfig.carversReachSummits()) return carvers;
        if (registries == null) return carvers;
        if (scale != liftedScale) {
            LIFTED.clear();
            liftedScale = scale;
        }
        List<Holder<WorldCarver>> key = new ArrayList<>();
        carvers.forEach(key::add);
        int liftScale = lifting ? scale : 1;
        return LIFTED.computeIfAbsent(List.copyOf(key), list -> {
            List<Holder<WorldCarver>> lifted = new ArrayList<>(list.size());
            for (Holder<WorldCarver> holder : list) lifted.add(lift(holder, liftScale));
            return List.copyOf(lifted);
        });
    }

    private static Holder<WorldCarver> lift(Holder<WorldCarver> holder, int scale) {
        String id = holder.unwrapKey().map(k -> k.identifier().toString()).orElse(null);
        if (CarverAltitudeRules.isExcluded(id)) return holder;
        WorldCarver lifted = liftValue(holder.value(), scale);
        return lifted == null ? holder : Holder.direct(lifted);
    }

    private static WorldCarver liftValue(WorldCarver carver, int scale) {
        RegistryAccess access = registries;
        Registry<com.mojang.serialization.MapCodec<? extends WorldCarver>> types = BuiltInRegistries.CARVER_TYPE;
        Identifier type = types.getKey(carver.codec());
        String typeId = type == null ? "?" : type.toString();

        RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, access);
        JsonElement encoded = WorldCarver.DIRECT_CODEC.encodeStart(ops, carver).result().orElse(null);
        if (!(encoded instanceof JsonObject root)) return warnOnce(typeId, "could not be serialized");

        String yBefore = String.valueOf(root.get("y"));
        String probabilityBefore = String.valueOf(root.get("probability"));
        int spanBefore = span(root.get("y"), VANILLA_MIN_Y, VANILLA_MAX_Y);
        boolean changed = liftAnchors(root, scale);
        changed |= liftDeclaredKeys(root, CarverAltitudeRules.altitudeKeys(typeId), scale);
        changed |= reachSummit(root.get("y"));
        if (!changed) return null;

        int spanAfter = span(root.get("y"), worldMinY, worldMaxY);
        if (TerrainDiffusionConfig.caveDensityCompensation() && spanBefore > 0 && spanAfter > spanBefore
                && root.has("probability") && root.get("probability").isJsonPrimitive()) {
            float probability = root.get("probability").getAsFloat();
            float compensated = Math.min(1.0f, probability * spanAfter / spanBefore);
            root.addProperty("probability", compensated);
        }

        WorldCarver rebuilt = WorldCarver.DIRECT_CODEC.parse(ops, root).result().orElse(null);
        if (rebuilt == null) return warnOnce(typeId, "could not be read back after lifting");
        if (LOGGED.add(typeId + "|" + yBefore)) {
            LOG.info("Lifted carver {} for world scale {}: y {} -> {}, probability {} -> {}",
                    typeId, scale, yBefore, root.get("y"), probabilityBefore, root.get("probability"));
        }
        return rebuilt;
    }

    /** Lifts every {@code {"absolute": y}} anchor in the tree. */
    private static boolean liftAnchors(JsonElement element, int scale) {
        boolean changed = false;
        if (element instanceof JsonObject object) {
            if (object.size() == 1 && object.has("absolute") && object.get("absolute").isJsonPrimitive()) {
                int authored = object.get("absolute").getAsInt();
                int lifted = ScaledAltitude.worldY(authored, scale);
                if (lifted != authored) {
                    object.addProperty("absolute", lifted);
                    return true;
                }
                return false;
            }
            for (String key : List.copyOf(object.keySet())) changed |= liftAnchors(object.get(key), scale);
        } else if (element instanceof JsonArray array) {
            for (JsonElement item : array) changed |= liftAnchors(item, scale);
        }
        return changed;
    }

    /** Lifts plain-number keys a mod declared as altitudes, running a band above sea level to the summit. */
    private static boolean liftDeclaredKeys(JsonElement element, Set<String> keys, int scale) {
        if (keys.isEmpty()) return false;
        boolean changed = false;
        if (element instanceof JsonObject object) {
            String topKey = null;
            int topAuthored = Integer.MIN_VALUE;
            for (String key : List.copyOf(object.keySet())) {
                JsonElement value = object.get(key);
                if (keys.contains(key) && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
                    int authored = value.getAsInt();
                    if (authored > topAuthored) {
                        topAuthored = authored;
                        topKey = key;
                    }
                    int lifted = ScaledAltitude.worldY(authored, scale);
                    if (lifted != authored) {
                        object.addProperty(key, lifted);
                        changed = true;
                    }
                } else {
                    changed |= liftDeclaredKeys(value, keys, scale);
                }
            }
            if (topKey != null && topAuthored > ScaledAltitude.SEA_LEVEL && TerrainDiffusionConfig.carversReachSummits()
                    && object.get(topKey).getAsInt() < worldMaxY) {
                object.addProperty(topKey, worldMaxY);
                changed = true;
            }
        } else if (element instanceof JsonArray array) {
            for (JsonElement item : array) changed |= liftDeclaredKeys(item, keys, scale);
        }
        return changed;
    }

    /**
     * Runs a uniform band whose authored top was above sea level to the top of the world. The band
     * was meant to reach the surface, and the surface is now much higher. Bands that stay below sea
     * level (deep caverns) keep their lifted top. Called after {@link #liftAnchors}, which leaves
     * anchors at or below sea level unchanged, so "still above sea level" means "authored above".
     */
    private static boolean reachSummit(JsonElement y) {
        if (!TerrainDiffusionConfig.carversReachSummits()) return false;
        if (!(y instanceof JsonObject provider) || !provider.has("max_inclusive")) return false;
        if (!(provider.get("max_inclusive") instanceof JsonObject top) || !top.has("absolute")) return false;
        int topY = top.get("absolute").getAsInt();
        if (topY <= ScaledAltitude.SEA_LEVEL || topY >= worldMaxY) return false;
        top.addProperty("absolute", worldMaxY);
        return true;
    }

    /** Height of a uniform height provider's band, or 0 when it is not a uniform band. */
    private static int span(JsonElement y, int minY, int maxY) {
        if (!(y instanceof JsonObject provider)) return 0;
        if (!"minecraft:uniform".equals(provider.has("type") ? provider.get("type").getAsString() : null)) return 0;
        Integer lo = resolve(provider.get("min_inclusive"), minY, maxY);
        Integer hi = resolve(provider.get("max_inclusive"), minY, maxY);
        if (lo == null || hi == null) return 0;
        return hi - lo + 1;
    }

    private static Integer resolve(JsonElement anchor, int minY, int maxY) {
        if (!(anchor instanceof JsonObject a)) return null;
        if (a.has("absolute")) return a.get("absolute").getAsInt();
        if (a.has("above_bottom")) return minY + a.get("above_bottom").getAsInt();
        if (a.has("below_top")) return maxY - a.get("below_top").getAsInt();
        return null;
    }

    private static WorldCarver warnOnce(String type, String what) {
        if (WARNED.add(type)) {
            LOG.warn("Carver {} {}; running it at its authored altitudes. Its caves will stop where"
                    + " a vanilla-height world ends.", type, what);
        }
        return null;
    }
}
