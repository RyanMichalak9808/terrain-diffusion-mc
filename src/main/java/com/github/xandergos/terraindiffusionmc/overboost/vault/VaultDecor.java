package com.github.xandergos.terraindiffusionmc.overboost.vault;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import net.minecraft.world.level.storage.loot.LootTable;

/**
 * Interiors for every {@link VaultModule}. Each module is drawn in a local frame of its room:
 * {@code u} runs across the room, {@code v} runs from the entrance ({@code v = 0}) to the back
 * wall, so "the back wall" and "facing the entrance" mean the same thing whichever way the room
 * was placed. Blocks in front of a doorway are left clear so every room stays walkable.
 */
final class VaultDecor {
    private VaultDecor() {
    }

    static final BlockState AIR = Blocks.AIR.defaultBlockState();

    /** Local frame of one room's interior. */
    static final class Frame {
        final VaultBuilder.Ctx k;
        final VaultPlanner.Room r;
        final int ox, oz, bx, bz, lx, lz, W, D, F, H;
        final boolean[] keep;

        Frame(VaultBuilder.Ctx k, VaultPlanner.Room r) {
            this.k = k;
            this.r = r;
            int ix0 = k.minX(r) + 1, ix1 = k.maxX(r) - 1, iz0 = k.minZ(r) + 1, iz1 = k.maxZ(r) - 1;
            int e = r.entrySide < 0 ? 2 : r.entrySide;
            bx = -VaultPlanner.DX[e];
            bz = -VaultPlanner.DZ[e];
            lx = -bz;
            lz = bx;
            ox = lx > 0 || (lx == 0 && bx > 0) ? ix0 : ix1;
            oz = lz > 0 || (lz == 0 && bz > 0) ? iz0 : iz1;
            int ex = ix1 - ix0 + 1, ez = iz1 - iz0 + 1;
            W = lx != 0 ? ex : ez;
            D = bx != 0 ? ex : ez;
            F = k.floor;
            H = r.height;
            keep = new boolean[W * D];
            markDoors();
        }

        int x(int u, int v) {
            return ox + lx * u + bx * v;
        }

        int z(int u, int v) {
            return oz + lz * u + bz * v;
        }

        boolean inside(int u, int v) {
            return u >= 0 && v >= 0 && u < W && v < D;
        }

        /** Marks the 3x2 interior patch in front of every doorway of this room. */
        private void markDoors() {
            VaultPlanner.Plan p = k.plan;
            for (int i = r.x; i < r.x + r.w; i++) {
                for (int j = r.z; j < r.z + r.d; j++) {
                    int c = j * VaultPlanner.G + i;
                    for (int s = 0; s < 4; s++) {
                        boolean gate = c == p.gateCell && s == p.gateSide;
                        if (!gate && !p.door[c * 4 + s]) continue;
                        int n = (j + VaultPlanner.DZ[s]) * VaultPlanner.G + (i + VaultPlanner.DX[s]);
                        if (!gate && p.room[n] == r.id) continue;
                        int cx = k.x0 + i * VaultBuilder.CELL + VaultBuilder.CELL / 2, cz = k.z0 + j * VaultBuilder.CELL + VaultBuilder.CELL / 2;
                        int wx = cx + VaultPlanner.DX[s] * (VaultBuilder.CELL / 2 - 1), wz = cz + VaultPlanner.DZ[s] * (VaultBuilder.CELL / 2 - 1);
                        int ax = VaultPlanner.DZ[s] != 0 ? 1 : 0, az = VaultPlanner.DX[s] != 0 ? 1 : 0;
                        for (int l = -1; l <= 1; l++) {
                            for (int in = 0; in <= 1; in++) {
                                mark(wx + ax * l - VaultPlanner.DX[s] * in, wz + az * l - VaultPlanner.DZ[s] * in);
                            }
                        }
                    }
                }
            }
        }

        private void mark(int x, int z) {
            for (int u = 0; u < W; u++) for (int v = 0; v < D; v++) if (x(u, v) == x && z(u, v) == z) keep[v * W + u] = true;
        }

        boolean kept(int u, int v) {
            return inside(u, v) && keep[v * W + u];
        }

        /** A block at height {@code dy} over the floor; refused in front of doorways (except the floor itself). */
        void put(int u, int v, int dy, BlockState s) {
            if (!inside(u, v)) return;
            if (dy >= 1 && dy <= 3 && keep[v * W + u]) return;
            if (dy >= H) return;
            k.set(x(u, v), F + dy, z(u, v), s);
        }

        /** Like {@link #put} but allowed anywhere: carpets, lights in the floor, things you walk over. */
        void soft(int u, int v, int dy, BlockState s) {
            if (!inside(u, v) || dy >= H) return;
            k.set(x(u, v), F + dy, z(u, v), s);
        }

        void column(int u, int v, int from, int to, BlockState s) {
            for (int y = from; y <= to; y++) put(u, v, y, s);
        }

        /** World direction pointing back toward the entrance. */
        Direction toEntrance() {
            return VaultBuilder.Ctx.dir(r.entrySide < 0 ? 2 : r.entrySide);
        }

        Direction lateral(int sign) {
            Direction d = delta(lx, 0, lz);
            return sign > 0 ? d : d.getOpposite();
        }

        float rand() {
            return k.random.nextFloat();
        }

        int cu() {
            return W / 2;
        }

        int cv() {
            return D / 2;
        }
    }

    /** The horizontal direction of a unit step (dx, dz), or null for (0, 0). */
    static Direction delta(int dx, int dy, int dz) {
        if (dx > 0) return Direction.EAST;
        if (dx < 0) return Direction.WEST;
        if (dz > 0) return Direction.SOUTH;
        if (dz < 0) return Direction.NORTH;
        return null;
    }

    static BlockState bars(boolean alongX) {
        BlockState b = Blocks.IRON_BARS.defaultBlockState();
        return alongX ? b.setValue(BlockStateProperties.EAST, true).setValue(BlockStateProperties.WEST, true)
                : b.setValue(BlockStateProperties.NORTH, true).setValue(BlockStateProperties.SOUTH, true);
    }

    static BlockState hanging(BlockState lantern) {
        return lantern.hasProperty(BlockStateProperties.HANGING) ? lantern.setValue(BlockStateProperties.HANGING, true) : lantern;
    }

    static BlockState facing(BlockState s, Direction d) {
        if (s.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) return s.setValue(BlockStateProperties.HORIZONTAL_FACING, d);
        if (s.hasProperty(BlockStateProperties.FACING)) return s.setValue(BlockStateProperties.FACING, d);
        return s;
    }

    static BlockState stair(BlockState s, Direction d) {
        return facing(s, d).setValue(BlockStateProperties.HALF, Half.BOTTOM);
    }

    static BlockState candles(int n) {
        return Blocks.CANDLE.defaultBlockState().setValue(BlockStateProperties.CANDLES, n).setValue(BlockStateProperties.LIT, true);
    }

    static BlockState topSlab(BlockState slab) {
        return slab.hasProperty(BlockStateProperties.SLAB_TYPE) ? slab.setValue(BlockStateProperties.SLAB_TYPE, SlabType.TOP) : slab;
    }

    static void loot(Frame f, int u, int v, int dy, BlockState container, ResourceKey<LootTable> table) {
        if (!f.inside(u, v)) return;
        BlockPos pos = new BlockPos(f.x(u, v), f.F + dy, f.z(u, v));
        f.k.level.setBlock(pos, container, 2);
        RandomizableContainer.setBlockEntityLootTable(f.k.level, f.k.random, pos, table);
    }

    /** A chandelier: chain from the ceiling and a light under it. */
    static void chandelier(Frame f, int u, int v, int drop) {
        int top = f.H - 1;
        for (int y = top; y > top - drop && y > 3; y--) f.soft(u, v, y, Blocks.IRON_CHAIN.defaultBlockState());
        int ly = Math.max(4, top - drop);
        if (ly < f.H) f.soft(u, v, ly, hanging(f.k.pal.lantern));
    }

    static void pillar(Frame f, int u, int v) {
        for (int y = 1; y < f.H; y++) f.put(u, v, y, y == 1 || y == f.H - 1 ? f.k.pal.trim : f.k.pal.pillar);
    }

    // ------------------------------------------------------------------------------------------

    static void decorate(VaultBuilder.Ctx k, VaultPlanner.Room r) {
        Frame f = new Frame(k, r);
        switch (r.kind) {
            case GREAT_HALL -> greatHall(f);
            case FLOODED_HALL -> floodedHall(f);
            case MUSHROOM_GROVE -> mushroomGrove(f);
            case THRONE_ROOM -> throneRoom(f);
            case COLLAPSED_HALL -> collapsedHall(f);
            case CHAPTER_HOUSE -> chapterHouse(f);
            case GALLERY -> gallery(f);
            case LIBRARY -> library(f);
            case CRYPT -> crypt(f);
            case FORGE -> forge(f);
            case BARRACKS -> barracks(f);
            case PRISON -> prison(f);
            case ORE_STORE -> oreStore(f);
            case AQUEDUCT -> aqueduct(f);
            case TREASURY -> treasury(f);
            case SHRINE -> shrine(f);
            case OSSUARY -> ossuary(f);
            case WELL -> well(f);
            case CISTERN -> cistern(f);
            case GEODE_NOOK -> geode(f);
            case STOREROOM -> storeroom(f);
            case ALCHEMY -> alchemy(f);
            case WATCHTOWER -> watchtower(f);
            case CROSSING -> crossing(f);
            case ROTUNDA -> rotunda(f);
            case SCULK_NOOK -> sculk(f);
            case LANTERN_ROOM -> lanternRoom(f);
            case MAP_ROOM -> mapRoom(f);
            case CORRIDOR, COLONNADE, CHASM_BRIDGE, RUINED_PASSAGE -> corridor(f);
        }
        if (r.treasure && r.kind != VaultModule.TREASURY) treasureChests(f);
    }

    /**
     * Two chests by the back wall, facing the entrance (the old vault's loot). They go on the
     * first free spot over a solid block in each column, so a dais or a low shelf lifts them up
     * instead of burying them.
     */
    static void treasureChests(Frame f) {
        BlockState chest = facing(Blocks.CHEST.defaultBlockState(), f.toEntrance());
        int placed = 0;
        // One row in from the back wall first: the wall row is where shelves, furnaces and piles go.
        for (int v : new int[]{f.D - 2, f.D - 1}) {
            for (int u : new int[]{f.cu() - 1, f.cu() + 1, f.cu() - 2, f.cu() + 2, f.cu()}) {
                if (placed == 2) return;
                if (!f.inside(u, v) || f.kept(u, v)) continue;
                for (int y = 1; y <= 4 && y < f.H - 1; y++) {
                    BlockState at = f.k.get(f.x(u, v), f.F + y, f.z(u, v));
                    BlockState below = f.k.get(f.x(u, v), f.F + y - 1, f.z(u, v));
                    BlockState above = f.k.get(f.x(u, v), f.F + y + 1, f.z(u, v));
                    if (!VaultBuilder.open(at) || !below.isSolidRender() || !above.isAir()) continue;
                    loot(f, u, v, y, chest, BuiltInLootTables.ANCIENT_CITY);
                    placed++;
                    break;
                }
            }
        }
    }

    // ------------------------------------------------------------------ 2x2 halls

    static void greatHall(Frame f) {
        VaultPalette p = f.k.pal;
        // Two rows of columns down the hall.
        for (int v = 2; v < f.D - 2; v += 3) {
            pillar(f, 2, v);
            pillar(f, f.W - 3, v);
            f.soft(2, v, 0, p.floorLight);
            f.soft(f.W - 3, v, 0, p.floorLight);
        }
        // Carpet aisle to a raised dais at the back.
        BlockState carpet = f.rand() < 0.5 ? VaultPalette.s("red_carpet") : VaultPalette.s("black_carpet");
        for (int v = 0; v < f.D - 3; v++) f.soft(f.cu(), v, 1, carpet);
        for (int u = 3; u < f.W - 3; u++) {
            f.put(u, f.D - 2, 1, p.floor);
            f.put(u, f.D - 1, 1, p.floor);
            f.put(u, f.D - 3, 1, stair(p.stairs, f.toEntrance().getOpposite()));
        }
        f.put(f.cu(), f.D - 1, 2, p.accent);
        f.put(f.cu() - 1, f.D - 1, 2, candles(3));
        f.put(f.cu() + 1, f.D - 1, 2, candles(2));
        chandelier(f, f.cu(), f.cv(), 3);
    }

    static void floodedHall(Frame f) {
        VaultPalette p = f.k.pal;
        BlockState water = Blocks.WATER.defaultBlockState();
        for (int u = 2; u < f.W - 2; u++) {
            for (int v = 2; v < f.D - 2; v++) {
                boolean path = u == f.cu() && (v & 1) == 0;
                f.soft(u, v, -2, p.floor);
                f.soft(u, v, -1, path ? p.pillar : water);
                f.soft(u, v, 0, path ? p.trim : water);
            }
        }
        for (int[] c : new int[][]{{1, 1}, {f.W - 2, 1}, {1, f.D - 2}, {f.W - 2, f.D - 2}}) {
            pillar(f, c[0], c[1]);
            f.put(c[0], c[1], 3, p.light);
        }
        f.soft(3, 3, -2, p.floorLight);
        f.soft(f.W - 4, f.D - 4, -2, p.floorLight);
        for (int i = 0; i < 4; i++) {
            int u = 2 + f.k.random.nextInt(f.W - 4), v = 2 + f.k.random.nextInt(f.D - 4);
            if (u != f.cu()) f.soft(u, v, 1, Blocks.LILY_PAD.defaultBlockState());
        }
    }

    static void mushroomGrove(Frame f) {
        for (int u = 0; u < f.W; u++) {
            for (int v = 0; v < f.D; v++) {
                f.soft(u, v, 0, f.rand() < 0.2 ? Blocks.ROOTED_DIRT.defaultBlockState() : Blocks.MOSS_BLOCK.defaultBlockState());
                if (f.kept(u, v)) continue;
                float r = f.rand();
                if (r < 0.18f) f.put(u, v, 1, Blocks.MOSS_CARPET.defaultBlockState());
                else if (r < 0.24f) f.put(u, v, 1, Blocks.RED_MUSHROOM.defaultBlockState());
                else if (r < 0.30f) f.put(u, v, 1, Blocks.BROWN_MUSHROOM.defaultBlockState());
                else if (r < 0.33f) f.put(u, v, 1, Blocks.AZALEA.defaultBlockState());
            }
        }
        // One or two small giant mushrooms.
        int n = 1 + f.k.random.nextInt(2);
        for (int i = 0; i < n; i++) {
            int u = 3 + f.k.random.nextInt(Math.max(1, f.W - 6)), v = 3 + f.k.random.nextInt(Math.max(1, f.D - 6));
            int top = Math.min(f.H - 2, 5 + f.k.random.nextInt(2));
            boolean red = f.rand() < 0.5;
            BlockState cap = (red ? Blocks.RED_MUSHROOM_BLOCK : Blocks.BROWN_MUSHROOM_BLOCK).defaultBlockState();
            for (int y = 1; y < top; y++) f.put(u, v, y, Blocks.MUSHROOM_STEM.defaultBlockState());
            for (int du = -1; du <= 1; du++) for (int dv = -1; dv <= 1; dv++) f.soft(u + du, v + dv, top, cap);
            f.soft(u, v, top - 1, Blocks.SHROOMLIGHT.defaultBlockState());
        }
        f.soft(f.cu(), f.cv(), f.H - 1, Blocks.SPORE_BLOSSOM.defaultBlockState());
        f.soft(2, 2, f.H - 1, Blocks.SHROOMLIGHT.defaultBlockState());
        f.soft(f.W - 3, f.D - 3, f.H - 1, Blocks.SHROOMLIGHT.defaultBlockState());
    }

    static void throneRoom(Frame f) {
        VaultPalette p = f.k.pal;
        for (int v = 1; v < f.D - 4; v += 2) {
            pillar(f, 1, v);
            pillar(f, f.W - 2, v);
        }
        // Two-step dais.
        for (int u = 2; u < f.W - 2; u++) {
            f.put(u, f.D - 4, 1, stair(p.stairs, f.toEntrance().getOpposite()));
            for (int v = f.D - 3; v < f.D; v++) {
                f.put(u, v, 1, p.floor);
                if (v >= f.D - 2) f.put(u, v, 2, v == f.D - 2 ? stair(p.stairs, f.toEntrance().getOpposite()) : p.floor);
            }
        }
        f.put(f.cu(), f.D - 1, 3, stair(p.stairs, f.toEntrance().getOpposite()));
        f.put(f.cu() - 1, f.D - 1, 3, p.accent);
        f.put(f.cu() + 1, f.D - 1, 3, p.accent);
        f.put(f.cu() - 1, f.D - 1, 4, p.light);
        f.put(f.cu() + 1, f.D - 1, 4, p.light);
        for (int v = 0; v < f.D - 4; v++) f.soft(f.cu(), v, 1, VaultPalette.s("purple_carpet"));
        chandelier(f, f.cu(), f.cv() - 1, 2);
    }

    static void collapsedHall(Frame f) {
        VaultPalette p = f.k.pal;
        // Broken columns.
        for (int v = 2; v < f.D - 2; v += 3) {
            for (int u : new int[]{2, f.W - 3}) {
                int h = 1 + f.k.random.nextInt(f.H - 1);
                for (int y = 1; y <= h && y < f.H; y++) f.put(u, v, y, y == h ? p.wallAlt : p.pillar);
            }
        }
        // A hole in the roof and rubble heaped under it.
        int hu = 3 + f.k.random.nextInt(Math.max(1, f.W - 6)), hv = 3 + f.k.random.nextInt(Math.max(1, f.D - 6));
        for (int du = -2; du <= 2; du++) {
            for (int dv = -2; dv <= 2; dv++) {
                if (du * du + dv * dv > 5) continue;
                int u = hu + du, v = hv + dv;
                if (!f.inside(u, v)) continue;
                f.k.set(f.x(u, v), f.F + f.H, f.z(u, v), AIR);
                int pile = 3 - Math.max(Math.abs(du), Math.abs(dv));
                for (int y = 1; y <= pile; y++) f.put(u, v, y, f.rand() < 0.3f ? Blocks.GRAVEL.defaultBlockState() : p.rubble);
            }
        }
        for (int i = 0; i < 8; i++) {
            int u = f.k.random.nextInt(f.W), v = f.k.random.nextInt(f.D);
            if (f.rand() < 0.5f) f.put(u, v, 1, p.rubble);
            else f.soft(u, v, f.H - 1, Blocks.COBWEB.defaultBlockState());
        }
        f.soft(1, 1, 0, p.floorLight);
        f.soft(f.W - 2, f.D - 2, 0, p.floorLight);
    }

    static void chapterHouse(Frame f) {
        VaultPalette p = f.k.pal;
        // Chamfered corners make the room read as an octagon.
        for (int u = 0; u < f.W; u++) {
            for (int v = 0; v < f.D; v++) {
                int du = Math.min(u, f.W - 1 - u), dv = Math.min(v, f.D - 1 - v);
                if (du + dv < 2) f.column(u, v, 1, f.H - 1, p.wall);
            }
        }
        // Central column with a ring of lights, benches facing it.
        pillar(f, f.cu(), f.cv());
        f.put(f.cu(), f.cv(), 3, p.light);
        for (int s = 0; s < 4; s++) {
            int du = VaultPlanner.DX[s], dv = VaultPlanner.DZ[s];
            f.soft(f.cu() + du, f.cv() + dv, 0, p.floorLight);
            int bu = f.cu() + du * 3, bv = f.cv() + dv * 3;
            Direction face = delta(-(f.lx * du + f.bx * dv), 0, -(f.lz * du + f.bz * dv));
            if (face == null) continue;
            for (int l = -1; l <= 1; l++) {
                int u = bu + (dv != 0 ? l : 0), v = bv + (du != 0 ? l : 0);
                f.put(u, v, 1, stair(p.stairs, face.getOpposite()));
            }
        }
        f.put(f.cu() - 3, f.D - 2, 1, facing(Blocks.LECTERN.defaultBlockState(), f.toEntrance()));
        f.put(f.cu() + 3, f.D - 2, 1, facing(Blocks.LECTERN.defaultBlockState(), f.toEntrance()));
    }

    // ------------------------------------------------------------------ 1x2 rooms

    static void gallery(Frame f) {
        VaultPalette p = f.k.pal;
        boolean deep = f.D >= f.W;
        int len = deep ? f.D : f.W;
        for (int i = 1; i < len - 1; i += 2) {
            if (deep) {
                pillar(f, 0, i);
                pillar(f, f.W - 1, i);
            } else {
                pillar(f, i, 0);
                pillar(f, i, f.D - 1);
            }
        }
        for (int i = 2; i < len - 1; i += 4) {
            if (deep) chandelier(f, f.cu(), i, 1);
            else chandelier(f, i, f.cv(), 1);
        }
        BlockState carpet = VaultPalette.s("gray_carpet");
        for (int i = 0; i < len; i++) {
            if (deep) f.soft(f.cu(), i, 1, carpet);
            else f.soft(i, f.cv(), 1, carpet);
        }
        // Plinths with an accent block between the columns.
        for (int i = 3; i < len - 1; i += 4) {
            if (deep) {
                f.put(1, i, 1, p.trim);
                f.put(1, i, 2, p.accent);
            } else {
                f.put(i, f.D - 2, 1, p.trim);
                f.put(i, f.D - 2, 2, p.accent);
            }
        }
    }

    static void library(Frame f) {
        VaultPalette p = f.k.pal;
        // Shelves on every wall, in bays.
        for (int u = 0; u < f.W; u++) {
            for (int v = 0; v < f.D; v++) {
                boolean edge = u == 0 || v == 0 || u == f.W - 1 || v == f.D - 1;
                if (!edge) continue;
                for (int y = 1; y < Math.min(f.H - 1, 5); y++) {
                    BlockState s = (u + v) % 4 == 0 ? p.pillar
                            : f.rand() < 0.15f ? Blocks.CHISELED_BOOKSHELF.defaultBlockState() : Blocks.BOOKSHELF.defaultBlockState();
                    f.put(u, v, y, s);
                }
            }
        }
        // Reading tables in the middle.
        int len = Math.max(f.W, f.D);
        boolean deep = f.D >= f.W;
        for (int i = 2; i < len - 2; i += 3) {
            int u = deep ? f.cu() : i, v = deep ? i : f.cv();
            f.put(u, v, 1, topSlab(p.slab));
            if (f.rand() < 0.5f) f.put(u, v, 2, candles(1 + f.k.random.nextInt(3)));
        }
        f.put(deep ? f.cu() : len - 2, deep ? f.D - 2 : f.cv(), 1, facing(Blocks.LECTERN.defaultBlockState(), f.toEntrance()));
        chandelier(f, f.cu(), f.cv(), 1);
    }

    static void crypt(Frame f) {
        VaultPalette p = f.k.pal;
        boolean deep = f.D >= f.W;
        int len = deep ? f.D : f.W;
        for (int i = 1; i < len - 1; i += 3) {
            for (int side : new int[]{0, 1}) {
                // A tomb two blocks long against the side wall, lid of slabs, candles on top.
                for (int j = 0; j < 2; j++) {
                    int u = deep ? (side == 0 ? j : f.W - 1 - j) : i;
                    int v = deep ? i : (side == 0 ? j : f.D - 1 - j);
                    f.put(u, v, 1, p.pillar);
                    f.put(u, v, 2, j == 1 && f.rand() < 0.6f ? candles(1 + f.k.random.nextInt(2)) : p.slab);
                }
            }
        }
        for (int i = 2; i < len; i += 4) {
            int u = deep ? f.cu() : i, v = deep ? i : f.cv();
            f.soft(u, v, f.H - 1, hanging(Blocks.SOUL_LANTERN.defaultBlockState()));
        }
        f.put(deep ? f.cu() : len - 1, deep ? f.D - 1 : f.cv(), 1, facing(Blocks.SKELETON_SKULL.defaultBlockState(), f.toEntrance()));
        for (int i = 0; i < 4; i++) f.soft(f.k.random.nextInt(f.W), f.k.random.nextInt(f.D), f.H - 1, Blocks.COBWEB.defaultBlockState());
    }

    static void forge(Frame f) {
        VaultPalette p = f.k.pal;
        Direction in = f.toEntrance();
        int bv = f.D - 1;
        // Furnaces along the back wall with a chimney hood over them.
        for (int u = 0; u < f.W; u++) {
            BlockState s = u % 2 == 0 ? Blocks.BLAST_FURNACE.defaultBlockState() : Blocks.FURNACE.defaultBlockState();
            f.put(u, bv, 1, facing(s, in));
            f.put(u, bv, 2, p.trim);
            for (int y = 3; y < f.H; y++) f.put(u, bv, y, p.wall);
        }
        f.put(f.cu(), bv, 2, Blocks.LAVA_CAULDRON.defaultBlockState());
        f.k.set(f.x(f.cu(), bv), f.F + f.H, f.z(f.cu(), bv), Blocks.CAMPFIRE.defaultBlockState());
        // Anvils and tables on the side walls.
        f.put(0, f.cv(), 1, facing(Blocks.ANVIL.defaultBlockState(), f.lateral(1)));
        f.put(f.W - 1, f.cv(), 1, Blocks.SMITHING_TABLE.defaultBlockState());
        f.put(0, 1, 1, Blocks.GRINDSTONE.defaultBlockState().setValue(BlockStateProperties.ATTACH_FACE, AttachFace.FLOOR));
        f.put(f.W - 1, 1, 1, Blocks.BARREL.defaultBlockState());
        f.put(f.W - 1, 1, 2, Blocks.BARREL.defaultBlockState());
        for (int v = 1; v < f.D - 1; v += 3) f.soft(f.cu(), v, 0, p.floorLight);
        f.soft(f.cu(), 1, 0, Blocks.MAGMA_BLOCK.defaultBlockState());
    }

    static void barracks(Frame f) {
        VaultPalette p = f.k.pal;
        boolean deep = f.D >= f.W;
        int len = deep ? f.D : f.W;
        BlockState wool = f.rand() < 0.5 ? VaultPalette.s("gray_wool") : VaultPalette.s("brown_wool");
        for (int i = 1; i < len - 1; i += 2) {
            for (int side : new int[]{0, 1}) {
                int u = deep ? (side == 0 ? 0 : f.W - 1) : i, v = deep ? i : (side == 0 ? 0 : f.D - 1);
                // Bunks: two slab beds stacked with a blanket of wool.
                f.put(u, v, 1, p.slab);
                f.put(u, v, 2, wool);
                f.put(u, v, 3, topSlab(p.slab));
            }
        }
        f.put(deep ? f.cu() : len - 1, deep ? f.D - 1 : f.cv(), 1, Blocks.BARREL.defaultBlockState());
        f.put(deep ? f.cu() + 1 : len - 1, deep ? f.D - 1 : f.cv() + 1, 1, Blocks.CRAFTING_TABLE.defaultBlockState());
        chandelier(f, f.cu(), f.cv(), 1);
    }

    static void prison(Frame f) {
        VaultPalette p = f.k.pal;
        boolean deep = f.D >= f.W;
        int len = deep ? f.D : f.W;
        // Cells along one long side, two blocks deep, fronted by bars.
        for (int i = 0; i < len; i++) {
            int u = deep ? 2 : i, v = deep ? i : 2;
            boolean divider = i % 3 == 0;
            for (int y = 1; y < f.H; y++) {
                BlockState s = divider ? p.wall : y <= 3 ? bars(f.lx == 0 ? deep : !deep) : p.wall;
                f.put(u, v, y, s);
            }
            if (divider) {
                for (int y = 1; y < f.H; y++) {
                    f.put(deep ? 1 : i, deep ? i : 1, y, p.wall);
                    f.put(deep ? 0 : i, deep ? i : 0, y, p.wall);
                }
            } else if (f.rand() < 0.3f) {
                f.put(deep ? 0 : i, deep ? i : 0, 1, facing(Blocks.SKELETON_SKULL.defaultBlockState(), f.toEntrance()));
            } else if (f.rand() < 0.3f) {
                f.soft(deep ? 1 : i, deep ? i : 1, f.H - 1, Blocks.COBWEB.defaultBlockState());
            }
        }
        for (int i = 2; i < len; i += 4) {
            int u = deep ? f.W - 2 : i, v = deep ? i : f.D - 2;
            f.soft(u, v, f.H - 1, Blocks.IRON_CHAIN.defaultBlockState());
            f.soft(u, v, f.H - 2, hanging(p.lantern));
        }
    }

    static void oreStore(Frame f) {
        BlockState[] ores = {Blocks.RAW_IRON_BLOCK.defaultBlockState(), Blocks.RAW_COPPER_BLOCK.defaultBlockState(),
                Blocks.COAL_BLOCK.defaultBlockState(), Blocks.IRON_ORE.defaultBlockState(), Blocks.DEEPSLATE_COAL_ORE.defaultBlockState()};
        for (int u = 0; u < f.W; u++) {
            for (int v = 0; v < f.D; v++) {
                boolean edge = u == 0 || v == 0 || u == f.W - 1 || v == f.D - 1;
                if (!edge) continue;
                int h = 1 + f.k.random.nextInt(3);
                for (int y = 1; y <= h; y++) f.put(u, v, y, ores[f.k.random.nextInt(ores.length)]);
            }
        }
        if (f.rand() < 0.35f) f.put(f.W - 1, f.D - 1, 1, Blocks.RAW_GOLD_BLOCK.defaultBlockState());
        f.put(f.cu(), f.D - 2, 1, Blocks.BARREL.defaultBlockState());
        chandelier(f, f.cu(), f.cv(), 1);
        for (int v = 1; v < f.D - 1; v += 2) f.soft(f.cu(), v, 0, Blocks.GRAVEL.defaultBlockState());
    }

    static void aqueduct(Frame f) {
        VaultPalette p = f.k.pal;
        boolean deep = f.D >= f.W;
        int len = deep ? f.D : f.W;
        BlockState water = Blocks.WATER.defaultBlockState();
        // A channel down the long axis with slab footbridges.
        for (int i = 0; i < len; i++) {
            for (int l = -1; l <= 1; l++) {
                int u = deep ? f.cu() + l : i, v = deep ? i : f.cv() + l;
                if (l == 0) {
                    f.soft(u, v, -1, p.floor);
                    f.soft(u, v, 0, water);
                    if (i % 4 == 2) f.soft(u, v, 1, p.slab);
                } else {
                    f.soft(u, v, 0, p.trim);
                }
            }
        }
        for (int i = 1; i < len - 1; i += 3) {
            int u0 = deep ? 0 : i, v0 = deep ? i : 0, u1 = deep ? f.W - 1 : i, v1 = deep ? i : f.D - 1;
            f.put(u0, v0, 2, p.floorLight);
            f.put(u1, v1, 2, p.floorLight);
            f.put(u0, v0, 1, p.pillar);
            f.put(u1, v1, 1, p.pillar);
        }
    }

    // ------------------------------------------------------------------ 1x1 rooms

    static void treasury(Frame f) {
        VaultPalette p = f.k.pal;
        for (int u = 1; u < f.W - 1; u++) f.put(u, f.D - 1, 1, p.accent);
        f.soft(f.cu(), f.cv(), 0, p.floorLight);
        f.put(0, f.D - 1, 1, p.pillar);
        f.put(f.W - 1, f.D - 1, 1, p.pillar);
        f.put(0, f.D - 1, 2, p.light);
        f.put(f.W - 1, f.D - 1, 2, p.light);
        BlockState chest = facing(Blocks.CHEST.defaultBlockState(), f.toEntrance());
        int v = f.D - 2;
        loot(f, f.cu() - 1, v, 1, chest, BuiltInLootTables.ANCIENT_CITY);
        loot(f, f.cu() + 1, v, 1, chest, BuiltInLootTables.ANCIENT_CITY);
        if (f.rand() < 0.5f) f.put(f.cu(), f.D - 1, 2, candles(4));
        chandelier(f, f.cu(), f.cv(), 1);
    }

    static void shrine(Frame f) {
        VaultPalette p = f.k.pal;
        int bv = f.D - 1;
        for (int u = 1; u < f.W - 1; u++) f.put(u, bv, 1, p.trim);
        f.put(f.cu(), bv, 2, p.accent);
        f.put(f.cu(), bv, 3, f.rand() < 0.5f ? Blocks.AMETHYST_CLUSTER.defaultBlockState() : candles(4));
        f.put(f.cu() - 1, bv, 2, candles(2));
        f.put(f.cu() + 1, bv, 2, candles(3));
        f.put(0, bv, 1, Blocks.POTTED_CRIMSON_ROOTS.defaultBlockState());
        f.put(f.W - 1, bv, 1, Blocks.POTTED_WARPED_ROOTS.defaultBlockState());
        for (int u = 1; u < f.W - 1; u++) f.soft(u, bv - 1, 1, VaultPalette.s("purple_carpet"));
        f.soft(f.cu(), 1, 0, p.floorLight);
    }

    static void ossuary(Frame f) {
        for (int u = 0; u < f.W; u++) {
            for (int v = 0; v < f.D; v++) {
                boolean edge = u == 0 || v == 0 || u == f.W - 1 || v == f.D - 1;
                if (f.rand() < 0.3f) f.soft(u, v, 0, Blocks.SOUL_SOIL.defaultBlockState());
                if (!edge) continue;
                for (int y = 1; y < f.H - 1; y++) {
                    if ((u + v + y) % 3 == 0) f.put(u, v, y, facing(Blocks.SKELETON_SKULL.defaultBlockState(), f.toEntrance()));
                    else f.put(u, v, y, Blocks.BONE_BLOCK.defaultBlockState());
                }
            }
        }
        f.soft(f.cu(), f.cv(), f.H - 1, hanging(Blocks.SOUL_LANTERN.defaultBlockState()));
        f.soft(f.cu(), f.cv(), 0, Blocks.SOUL_SOIL.defaultBlockState());
        f.put(f.cu(), f.cv(), 1, Blocks.SOUL_CAMPFIRE.defaultBlockState());
    }

    static void well(Frame f) {
        VaultPalette p = f.k.pal;
        int cu = f.cu(), cv = f.cv();
        for (int du = -1; du <= 1; du++) {
            for (int dv = -1; dv <= 1; dv++) {
                boolean rim = du != 0 || dv != 0;
                if (rim) {
                    f.put(cu + du, cv + dv, 1, (du == 0 || dv == 0) ? p.slab : p.trim);
                    // The shaft is lined all the way down so it never leaks into a cave below.
                    for (int y = -4; y <= -1; y++) f.soft(cu + du, cv + dv, y, p.foundation);
                } else {
                    for (int y = -3; y <= 0; y++) f.soft(cu, cv, y, Blocks.WATER.defaultBlockState());
                    f.soft(cu, cv, -4, p.floorLight);
                }
            }
        }
        for (int y = f.H - 1; y >= 3; y--) f.soft(cu, cv, y, Blocks.IRON_CHAIN.defaultBlockState());
        f.soft(cu, cv, 2, hanging(p.lantern));
    }

    static void cistern(Frame f) {
        VaultPalette p = f.k.pal;
        for (int u = 1; u < f.W - 1; u++) {
            for (int v = 1; v < f.D - 1; v++) {
                if (u == f.cu() && v == f.cv()) continue;
                f.soft(u, v, -1, p.floor);
                f.soft(u, v, 0, Blocks.WATER.defaultBlockState());
            }
        }
        pillar(f, f.cu(), f.cv());
        f.put(f.cu(), f.cv(), 2, p.light);
        f.soft(1, 1, -1, p.floorLight);
        f.soft(f.W - 2, f.D - 2, -1, p.floorLight);
    }

    static void geode(Frame f) {
        for (int u = 0; u < f.W; u++) {
            for (int v = 0; v < f.D; v++) {
                boolean edge = u == 0 || v == 0 || u == f.W - 1 || v == f.D - 1;
                f.soft(u, v, 0, edge ? Blocks.CALCITE.defaultBlockState() : Blocks.AMETHYST_BLOCK.defaultBlockState());
                if (!edge) continue;
                for (int y = 1; y < f.H - 1; y++) {
                    float r = f.rand();
                    if (r < 0.35f) f.put(u, v, y, Blocks.AMETHYST_BLOCK.defaultBlockState());
                    else if (r < 0.45f) f.put(u, v, y, Blocks.BUDDING_AMETHYST.defaultBlockState());
                    else if (r < 0.55f) f.put(u, v, y, Blocks.CALCITE.defaultBlockState());
                }
            }
        }
        for (int i = 0; i < 4; i++) {
            int u = 1 + f.k.random.nextInt(f.W - 2), v = 1 + f.k.random.nextInt(f.D - 2);
            f.put(u, v, 1, Blocks.AMETHYST_CLUSTER.defaultBlockState());
        }
        f.soft(f.cu(), f.cv(), f.H - 1, Blocks.PEARLESCENT_FROGLIGHT.defaultBlockState());
    }

    static void storeroom(Frame f) {
        VaultPalette p = f.k.pal;
        boolean looted = false;
        for (int u = 0; u < f.W; u++) {
            for (int v = 0; v < f.D; v++) {
                boolean edge = u == 0 || v == 0 || u == f.W - 1 || v == f.D - 1;
                if (!edge || f.kept(u, v) || f.rand() < 0.3f) continue;
                int h = 1 + f.k.random.nextInt(3);
                for (int y = 1; y <= h; y++) {
                    BlockState s = f.rand() < 0.6f ? Blocks.BARREL.defaultBlockState()
                            : f.rand() < 0.5f ? Blocks.SPRUCE_PLANKS.defaultBlockState() : Blocks.HAY_BLOCK.defaultBlockState();
                    f.put(u, v, y, s);
                }
                if (!looted && v == f.D - 1) {
                    loot(f, u, v, 1, Blocks.BARREL.defaultBlockState(), BuiltInLootTables.SIMPLE_DUNGEON);
                    looted = true;
                }
            }
        }
        chandelier(f, f.cu(), f.cv(), 1);
        f.soft(f.cu(), f.cv(), 0, p.floorLight);
    }

    static void alchemy(Frame f) {
        VaultPalette p = f.k.pal;
        int bv = f.D - 1;
        for (int u = 0; u < f.W; u++) f.put(u, bv, 1, topSlab(p.slab));
        f.put(f.cu(), bv, 2, Blocks.BREWING_STAND.defaultBlockState());
        f.put(f.cu() - 1, bv, 2, Blocks.POTTED_RED_MUSHROOM.defaultBlockState());
        f.put(f.cu() + 1, bv, 2, Blocks.POTTED_BROWN_MUSHROOM.defaultBlockState());
        f.put(0, bv, 2, candles(2));
        f.put(0, f.cv(), 1, Blocks.WATER_CAULDRON.defaultBlockState().setValue(BlockStateProperties.LEVEL_CAULDRON, 3));
        f.put(f.W - 1, f.cv(), 1, Blocks.BOOKSHELF.defaultBlockState());
        f.put(f.W - 1, f.cv(), 2, Blocks.BOOKSHELF.defaultBlockState());
        f.put(f.W - 1, f.cv() - 1, 1, Blocks.BARREL.defaultBlockState());
        chandelier(f, f.cu(), f.cv(), 1);
    }

    static void watchtower(Frame f) {
        VaultPalette p = f.k.pal;
        int bv = f.D - 1;
        int deck = f.H - 4;
        // A gallery deck along the back, reached by a ladder, with slits in the walls.
        for (int u = 0; u < f.W; u++) {
            for (int v = bv - 1; v <= bv; v++) f.soft(u, v, deck, p.slab.hasProperty(BlockStateProperties.SLAB_TYPE) ? topSlab(p.slab) : p.floor);
        }
        // Ladder up the back wall, through a hole in the deck.
        BlockState ladder = Blocks.LADDER.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, f.toEntrance());
        for (int y = 1; y <= deck + 1 && y < f.H; y++) f.soft(f.cu(), bv, y, ladder);
        for (int u = 0; u < f.W; u += f.W - 1) {
            for (int v = 0; v < f.D; v += 2) {
                int sx = f.x(u, v) + (u == 0 ? -f.lx : f.lx), sz = f.z(u, v) + (u == 0 ? -f.lz : f.lz);
                f.k.set(sx, f.F + deck + 2, sz, AIR);
            }
        }
        f.soft(0, bv, deck + 1, p.lantern);
        f.soft(f.W - 1, bv, deck + 1, p.lantern);
        f.soft(f.cu(), f.cv(), 0, p.floorLight);
        pillar(f, 0, 0);
        pillar(f, f.W - 1, 0);
    }

    static void crossing(Frame f) {
        VaultPalette p = f.k.pal;
        for (int i = 0; i < Math.max(f.W, f.D); i++) {
            f.soft(f.cu(), i, 0, p.trim);
            f.soft(i, f.cv(), 0, p.trim);
        }
        f.soft(f.cu(), f.cv(), 0, p.floorLight);
        for (int[] c : new int[][]{{0, 0}, {f.W - 1, 0}, {0, f.D - 1}, {f.W - 1, f.D - 1}}) {
            pillar(f, c[0], c[1]);
            f.put(c[0], c[1], 2, p.light);
        }
        chandelier(f, f.cu(), f.cv(), 2);
    }

    static void rotunda(Frame f) {
        VaultPalette p = f.k.pal;
        for (int[] c : new int[][]{{0, 0}, {f.W - 1, 0}, {0, f.D - 1}, {f.W - 1, f.D - 1}}) f.column(c[0], c[1], 1, f.H - 1, p.wall);
        f.put(f.cu(), f.cv(), 1, p.trim);
        f.put(f.cu(), f.cv(), 2, p.pillar);
        f.put(f.cu(), f.cv(), 3, p.accent);
        f.put(f.cu(), f.cv(), 4, p.light);
        for (int s = 0; s < 4; s++) f.soft(f.cu() + 2 * VaultPlanner.DX[s], f.cv() + 2 * VaultPlanner.DZ[s], 0, p.floorLight);
    }

    static void sculk(Frame f) {
        for (int u = 0; u < f.W; u++) {
            for (int v = 0; v < f.D; v++) {
                if (f.rand() < 0.55f) f.soft(u, v, 0, Blocks.SCULK.defaultBlockState());
                boolean edge = u == 0 || v == 0 || u == f.W - 1 || v == f.D - 1;
                if (edge && f.rand() < 0.4f) f.put(u, v, 1, Blocks.SCULK.defaultBlockState());
            }
        }
        f.put(f.cu(), f.D - 1, 1, Blocks.SCULK_CATALYST.defaultBlockState());
        f.put(1, f.D - 1, 1, Blocks.SCULK_SENSOR.defaultBlockState());
        f.soft(f.cu(), f.cv(), f.H - 1, hanging(Blocks.SOUL_LANTERN.defaultBlockState()));
    }

    static void lanternRoom(Frame f) {
        VaultPalette p = f.k.pal;
        for (int u = 0; u < f.W; u += 2) {
            for (int v = 0; v < f.D; v += 2) {
                int drop = 1 + f.k.random.nextInt(Math.max(1, f.H - 4));
                for (int y = f.H - 1; y > f.H - 1 - drop + 1; y--) f.soft(u, v, y, Blocks.IRON_CHAIN.defaultBlockState());
                f.soft(u, v, f.H - drop, hanging(f.rand() < 0.5f ? p.lantern : Blocks.SOUL_LANTERN.defaultBlockState()));
            }
        }
        f.soft(f.cu(), f.cv(), 0, p.accent);
    }

    static void mapRoom(Frame f) {
        VaultPalette p = f.k.pal;
        f.put(f.cu(), f.cv(), 1, Blocks.CARTOGRAPHY_TABLE.defaultBlockState());
        f.put(f.cu() - 1, f.cv(), 1, topSlab(p.slab));
        f.put(f.cu() + 1, f.cv(), 1, topSlab(p.slab));
        f.put(f.cu() - 1, f.cv(), 2, candles(1));
        f.put(f.cu(), f.D - 1, 1, facing(Blocks.LECTERN.defaultBlockState(), f.toEntrance()));
        f.put(0, f.D - 1, 1, Blocks.BOOKSHELF.defaultBlockState());
        f.put(f.W - 1, f.D - 1, 1, Blocks.BOOKSHELF.defaultBlockState());
        f.put(0, f.D - 1, 2, p.lantern);
        chandelier(f, f.cu(), f.cv() - 1, 1);
        for (int u = 1; u < f.W - 1; u++) f.soft(u, f.cv() - 1, 1, VaultPalette.s("light_blue_carpet"));
    }

    // ------------------------------------------------------------------ corridors

    /**
     * Corridor cells: the path is a 3-wide cross from the middle to each doorway. Plain and ruined
     * passages fill the rest with masonry; colonnades leave it open behind columns; chasm bridges
     * drop it into a pit spanned by a one-block walkway.
     */
    static void corridor(Frame f) {
        VaultPalette p = f.k.pal;
        VaultModule kind = f.r.kind;
        int c = f.r.z * VaultPlanner.G + f.r.x;
        boolean[] open = new boolean[4];
        for (int s = 0; s < 4; s++) open[s] = f.k.plan.door[c * 4 + s] || (c == f.k.plan.gateCell && s == f.k.plan.gateSide);
        int ix0 = f.k.minX(f.r) + 1, iz0 = f.k.minZ(f.r) + 1, n = VaultBuilder.CELL - 1, m = n / 2;
        for (int a = 0; a < n; a++) {
            for (int b = 0; b < n; b++) {
                int x = ix0 + a, z = iz0 + b;
                boolean core = Math.abs(a - m) <= 1 && Math.abs(b - m) <= 1;
                boolean path = core
                        || (Math.abs(a - m) <= 1 && ((b < m && open[0]) || (b > m && open[2])))
                        || (Math.abs(b - m) <= 1 && ((a > m && open[1]) || (a < m && open[3])));
                boolean centre = (a == m && ((b <= m && open[0]) || (b >= m && open[2])))
                        || (b == m && ((a >= m && open[1]) || (a <= m && open[3]))) || (a == m && b == m);
                switch (kind) {
                    case CHASM_BRIDGE -> {
                        if (!centre) {
                            for (int y = f.F - 4; y <= f.F; y++) {
                                // Never open the pit next to a lava or water pocket in the rock.
                                boolean wet = false;
                                for (Direction d : Direction.Plane.HORIZONTAL) {
                                    wet |= !f.k.get(x + d.getStepX(), y, z + d.getStepZ()).getFluidState().isEmpty();
                                }
                                if (!f.k.get(x, y - 1, z).getFluidState().isEmpty()) wet = true;
                                f.k.set(x, y, z, wet ? f.k.pal.foundation : y == f.F - 4 ? Blocks.MAGMA_BLOCK.defaultBlockState() : AIR);
                            }
                        } else {
                            f.k.set(x, f.F, z, p.trim);
                            f.k.set(x, f.F - 1, z, p.foundation);
                        }
                        if (!path && ((a + b) & 1) == 0) {
                            for (int y = f.F + f.H - 1; y >= f.F + f.H - 2; y--) f.k.set(x, y, z, Blocks.IRON_CHAIN.defaultBlockState());
                        }
                    }
                    case COLONNADE -> {
                        if (!path && (a == 0 || a == n - 1 || b == 0 || b == n - 1) && ((a + b) & 1) == 0) {
                            for (int y = f.F + 1; y < f.F + f.H; y++) f.k.set(x, y, z, p.pillar);
                        } else if (!path) {
                            f.k.set(x, f.F, z, p.trim);
                        }
                    }
                    case RUINED_PASSAGE -> {
                        if (!path) {
                            for (int y = f.F + 1; y < f.F + f.H; y++) {
                                if (f.rand() < 0.85f) f.k.set(x, y, z, f.rand() < 0.4f ? p.rubble : p.wallAlt);
                            }
                        } else if (!centre && f.rand() < 0.15f) {
                            f.k.set(x, f.F + 1, z, p.rubble);
                        } else if (f.rand() < 0.1f) {
                            f.k.set(x, f.F + f.H - 1, z, Blocks.COBWEB.defaultBlockState());
                        }
                    }
                    default -> {
                        if (!path) for (int y = f.F + 1; y < f.F + f.H; y++) f.k.set(x, y, z, f.k.wall());
                    }
                }
            }
        }
        int cx = ix0 + m, cz = iz0 + m;
        f.k.set(cx, f.F + f.H, cz, p.light);
        if (kind == VaultModule.COLONNADE) f.k.set(cx, f.F, cz, p.floorLight);
    }
}
