package com.github.xandergos.terraindiffusionmc.overboost.vault;

import com.github.xandergos.terraindiffusionmc.underlands.UnderlandsLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Finds a spot for an Abyssal Vault on an underlands cavern floor, asks {@link VaultPlanner} for a
 * module layout that fits the open floor there, and builds it.
 *
 * <p>Keeps the 3.5.4 placement rules: every cell the vault uses has ground close below across its
 * whole footprint and open cavern above (so nothing hangs over a drop or sits buried in rock),
 * foundations run down to the ground under every column, and the gate opens onto a paved,
 * cleared doorstep. The whole vault, doorstep included, stays within 21 blocks of the chunk centre
 * (23 with the one-block centre nudges, counting the approach that is only read), inside the
 * 3x3 chunks decoration may read and write.</p>
 */
public final class VaultBuilder {
    static final int G = VaultPlanner.G, CELL = VaultPlanner.CELL;
    /** Half the grid's width in blocks. */
    static final int HALF = G * CELL / 2;
    /** Most the ground may fall away under a cell (foundations fill it). */
    static final int MAX_DROP = 10;
    /**
     * Most the cave floor just beyond the doorstep may sit below it: one block, a step a player
     * can jump, so the gate is never stranded on top of a wall nobody can climb.
     */
    static final int DOORSTEP_DROP = 1;
    /** Most the ground may rise into a cell (the rooms clear it). */
    static final int MAX_BUMP = 2;
    /** Tallest room the open-height probe looks for. */
    static final int PROBE_TOP = 15;

    /** What a successful build reports, for logs and the debug command. */
    public record Result(int centerX, int floorY, int centerZ, VaultPlanner.Plan plan) {
        /** The block just outside the gate, in the middle of the doorstep. */
        public int gateX() {
            return centerX - HALF + (plan.gateCell % G) * CELL + CELL / 2 + VaultPlanner.DX[plan.gateSide] * (CELL / 2 + 2);
        }

        public int gateZ() {
            return centerZ - HALF + (plan.gateCell / G) * CELL + CELL / 2 + VaultPlanner.DZ[plan.gateSide] * (CELL / 2 + 2);
        }

        public String describe() {
            StringBuilder sb = new StringBuilder();
            sb.append(plan.palette.id()).append(", ").append(plan.cells()).append(" cells, ").append(plan.rooms.size()).append(" modules: ");
            List<String> names = new ArrayList<>();
            for (VaultPlanner.Room r : plan.rooms) names.add(r.kind.id() + (r.treasure ? "*" : ""));
            sb.append(String.join(" ", names));
            sb.append("; gate at ").append(gateX()).append(' ').append(floorY + 1).append(' ').append(gateZ());
            return sb.toString();
        }
    }

    private VaultBuilder() {
    }

    public static Result tryPlace(WorldGenLevel level, UnderlandsLayout layout, long seed, int x, int z) {
        int tries = 0;
        for (int[] o : new int[][]{{0, 0}, {1, -1}, {-1, 1}, {-1, -1}, {1, 1}}) {
            int cx = x + o[0], cz = z + o[1];
            for (int floor : floorsUnder(level, layout, cx, cz)) {
                if (floor - MAX_DROP <= layout.minY() + 5) continue;
                if (++tries > 12) return null;
                Probe probe = new Probe(level, cx, cz, floor);
                // Cheap reject: the middle must be usable before the whole grid is probed.
                int mid = (G / 2) * G + G / 2;
                if (probe.openHeight(mid) < VaultModule.TREASURY.minHeight
                        && probe.openHeight(mid - 1) < VaultModule.TREASURY.minHeight
                        && probe.openHeight(mid - G) < VaultModule.TREASURY.minHeight) continue;
                int[] open = new int[G * G];
                for (int c = 0; c < G * G; c++) open[c] = probe.openHeight(c);
                int band = depthBand(layout, floor);
                VaultPlanner.Plan plan = VaultPlanner.plan(seed ^ (floor * 0x9E3779B97F4A7C15L), open, probe::doorstep, band);
                if (plan == null) continue;
                build(level, layout, RandomSource.create(seed), plan, cx, cz, floor);
                return new Result(cx, floor, cz, plan);
            }
        }
        return null;
    }

    static int depthBand(UnderlandsLayout layout, int floor) {
        float f = (floor - layout.floorY()) / (float) Math.max(1, layout.topY() - layout.floorY());
        return f < 0.33f ? 2 : f < 0.66f ? 1 : 0;
    }

    static boolean open(BlockState s) {
        return s.isAir() || s.canBeReplaced();
    }

    static boolean dry(BlockState s) {
        return open(s) && s.getFluidState().isEmpty();
    }

    static boolean ground(BlockState s) {
        return !open(s) && s.getFluidState().isEmpty();
    }

    /** Underlands floors under (x, z) with at least 12 blocks of air above, highest first. */
    static int[] floorsUnder(WorldGenLevel level, UnderlandsLayout layout, int x, int z) {
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        int[] found = new int[8];
        int n = 0;
        int air = 0;
        for (int y = layout.topY(); y > layout.floorY() && n < found.length; y--) {
            BlockState s = level.getBlockState(p.set(x, y, z));
            if (s.isAir()) {
                air++;
            } else {
                if (air >= 12 && s.getFluidState().isEmpty()) found[n++] = y;
                air = 0;
            }
        }
        return Arrays.copyOf(found, n);
    }

    /** Measures, lazily, how much open cavern stands over each cell at one floor level. */
    static final class Probe {
        final WorldGenLevel level;
        final int x0, z0, floor;
        final int[] cache = new int[G * G];
        final BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();

        Probe(WorldGenLevel level, int cx, int cz, int floor) {
            this.level = level;
            this.x0 = cx - HALF;
            this.z0 = cz - HALF;
            this.floor = floor;
            Arrays.fill(cache, -1);
        }

        int openHeight(int c) {
            if (c < 0 || c >= G * G) return 0;
            if (cache[c] >= 0) return cache[c];
            int bx = x0 + (c % G) * CELL, bz = z0 + (c / G) * CELL;
            int[] h = new int[16];
            int n = 0;
            for (int i = 0; i <= CELL; i += 2) {
                for (int j = 0; j <= CELL; j += 2) {
                    int col = column(bx + i, bz + j);
                    if (col < 0) return cache[c] = 0;
                    h[n++] = col;
                }
            }
            Arrays.sort(h, 0, n);
            // One stalagmite may poke into a cell; the second lowest column decides.
            int v = h[Math.min(1, n - 1)];
            return cache[c] = v < 4 ? 0 : v;
        }

        /** Open height over the floor at one column, or -1 when the ground is not close below. */
        int column(int x, int z) {
            return column(x, z, MAX_DROP);
        }

        int column(int x, int z, int maxDrop) {
            boolean grounded = false;
            for (int y = floor + MAX_BUMP; y >= floor - maxDrop; y--) {
                if (ground(level.getBlockState(p.set(x, y, z)))) {
                    grounded = true;
                    break;
                }
            }
            if (!grounded) return -1;
            // No lava or water where the rooms go: clearing it would let it pour into the vault.
            for (int y = floor + 1; y <= floor + 4; y++) {
                if (!level.getBlockState(p.set(x, y, z)).getFluidState().isEmpty()) return -1;
            }
            int k = MAX_BUMP;
            while (k < PROBE_TOP && dry(level.getBlockState(p.set(x, floor + k + 1, z)))) k++;
            return k;
        }

        /** Just beyond the doorstep: a spot a player can stand on and step up from (ground at floor-1 to floor+1). */
        boolean approach(int x, int z) {
            if (!dry(level.getBlockState(p.set(x, floor + 2, z))) || !dry(level.getBlockState(p.set(x, floor + 3, z)))) return false;
            for (int y = floor + 1; y >= floor - DOORSTEP_DROP; y--) {
                BlockState s = level.getBlockState(p.set(x, y, z));
                if (ground(s)) return true;
                if (!dry(s)) return false;
            }
            return false;
        }

        /**
         * The 5x3 doorstep outside a cell's wall: ground close below and open to head height, and
         * no lava or water on it or right next to it (the doorstep is cleared, so a pool beside it
         * would flow in).
         */
        boolean doorstep(int c, int side) {
            int bx = x0 + (c % G) * CELL + CELL / 2, bz = z0 + (c / G) * CELL + CELL / 2;
            int ox = bx + VaultPlanner.DX[side] * (CELL / 2), oz = bz + VaultPlanner.DZ[side] * (CELL / 2);
            int lx = VaultPlanner.DZ[side] != 0 ? 1 : 0, lz = VaultPlanner.DX[side] != 0 ? 1 : 0;
            for (int out = 1; out <= 3; out++) {
                for (int l = -2; l <= 2; l++) {
                    int x = ox + VaultPlanner.DX[side] * out + lx * l, z = oz + VaultPlanner.DZ[side] * out + lz * l;
                    int col = column(x, z);
                    if (col < 4) return false;
                }
            }
            for (int out = 1; out <= 4; out++) {
                for (int l = -3; l <= 3; l++) {
                    int x = ox + VaultPlanner.DX[side] * out + lx * l, z = oz + VaultPlanner.DZ[side] * out + lz * l;
                    for (int y = floor; y <= floor + 4; y++) {
                        if (!level.getBlockState(p.set(x, y, z)).getFluidState().isEmpty()) return false;
                    }
                    if (out == 4 && Math.abs(l) <= 1 && !approach(x, z)) return false;
                }
            }
            return true;
        }
    }

    // ------------------------------------------------------------------------------------------

    static void build(WorldGenLevel level, UnderlandsLayout layout, RandomSource random, VaultPlanner.Plan plan, int cx, int cz, int floor) {
        Ctx k = new Ctx(level, layout, random, plan, cx - HALF, cz - HALF, floor);
        List<VaultPlanner.Room> order = new ArrayList<>(plan.rooms);
        order.sort(Comparator.comparingInt(r -> r.height));
        for (VaultPlanner.Room r : order) k.shell(r);
        k.foundations();
        for (VaultPlanner.Room r : order) VaultDecor.decorate(k, r);
        k.doors();
        k.gate();
    }

    /** Build context: the grid origin, floor, palette and helpers shared by the module builders. */
    static final class Ctx {
        final WorldGenLevel level;
        final UnderlandsLayout layout;
        final RandomSource random;
        final VaultPlanner.Plan plan;
        final VaultPalette pal;
        final int x0, z0, floor;
        final BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();

        Ctx(WorldGenLevel level, UnderlandsLayout layout, RandomSource random, VaultPlanner.Plan plan, int x0, int z0, int floor) {
            this.level = level;
            this.layout = layout;
            this.random = random;
            this.plan = plan;
            this.pal = plan.palette;
            this.x0 = x0;
            this.z0 = z0;
            this.floor = floor;
        }

        void set(int x, int y, int z, BlockState s) {
            level.setBlock(p.set(x, y, z), s, 2);
        }

        BlockState get(int x, int y, int z) {
            return level.getBlockState(p.set(x, y, z));
        }

        int minX(VaultPlanner.Room r) {
            return x0 + r.x * CELL;
        }

        int maxX(VaultPlanner.Room r) {
            return x0 + (r.x + r.w) * CELL;
        }

        int minZ(VaultPlanner.Room r) {
            return z0 + r.z * CELL;
        }

        int maxZ(VaultPlanner.Room r) {
            return z0 + (r.z + r.d) * CELL;
        }

        BlockState wall() {
            return random.nextFloat() < 0.13f ? pal.wallAlt : pal.wall;
        }

        void shell(VaultPlanner.Room r) {
            int ax = minX(r), bx = maxX(r), az = minZ(r), bz = maxZ(r), top = floor + r.height;
            for (int x = ax; x <= bx; x++) {
                for (int z = az; z <= bz; z++) {
                    boolean wx = x == ax || x == bx, wz = z == az || z == bz;
                    for (int y = floor; y <= top; y++) {
                        BlockState s;
                        if (y == floor) s = (wx || wz) ? pal.foundation : pal.floor;
                        else if (y == top) s = pal.ceiling;
                        else if (wx && wz) s = pal.pillar;
                        else if (wx || wz) s = y == floor + 1 ? pal.trim : wall();
                        else s = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
                        set(x, y, z, s);
                    }
                }
            }
            // Pilasters where a cell boundary crosses a long wall, so big rooms read as modules.
            for (int i = 1; i < r.w; i++) {
                int x = ax + i * CELL;
                for (int y = floor + 1; y < top; y++) {
                    set(x, y, az, pal.pillar);
                    set(x, y, bz, pal.pillar);
                }
            }
            for (int j = 1; j < r.d; j++) {
                int z = az + j * CELL;
                for (int y = floor + 1; y < top; y++) {
                    set(ax, y, z, pal.pillar);
                    set(bx, y, z, pal.pillar);
                }
            }
            // Cornice under the ceiling of the taller rooms.
            if (r.height >= 7) {
                for (int x = ax + 1; x < bx; x++) {
                    set(x, top - 1, az + 1, pal.trim);
                    set(x, top - 1, bz - 1, pal.trim);
                }
                for (int z = az + 1; z < bz; z++) {
                    set(ax + 1, top - 1, z, pal.trim);
                    set(bx - 1, top - 1, z, pal.trim);
                }
            }
        }

        /** Every column under the vault's floor (and the doorstep) is filled down to the ground. */
        void foundations() {
            for (int c = 0; c < G * G; c++) {
                if (plan.room[c] < 0) continue;
                int bx = x0 + (c % G) * CELL, bz = z0 + (c / G) * CELL;
                for (int x = bx; x <= bx + CELL; x++) for (int z = bz; z <= bz + CELL; z++) footing(x, z);
            }
        }

        void footing(int x, int z) {
            for (int y = floor - 1; y > layout.minY() + 5; y--) {
                BlockState s = get(x, y, z);
                if (ground(s)) break;
                set(x, y, z, ((x + z) & 3) == 0 ? pal.wallAlt : pal.foundation);
            }
        }

        /** Openings between rooms: 3 wide, 3 tall, in the middle of each shared cell edge. */
        void doors() {
            for (int c = 0; c < G * G; c++) {
                for (int s = 1; s <= 2; s++) {
                    if (!plan.door[c * 4 + s]) continue;
                    int n = c + (s == 1 ? 1 : G);
                    if (plan.room[n] == plan.room[c]) continue;
                    int h = Math.min(plan.roomAt(c).height, plan.roomAt(n).height);
                    opening(c, s, Math.min(3, h - 1), true);
                }
            }
        }

        void opening(int c, int side, int h, boolean lintel) {
            int bx = x0 + (c % G) * CELL + CELL / 2, bz = z0 + (c / G) * CELL + CELL / 2;
            int wx = bx + VaultPlanner.DX[side] * (CELL / 2), wz = bz + VaultPlanner.DZ[side] * (CELL / 2);
            int lx = VaultPlanner.DZ[side] != 0 ? 1 : 0, lz = VaultPlanner.DX[side] != 0 ? 1 : 0;
            for (int l = -1; l <= 1; l++) {
                for (int y = floor + 1; y <= floor + h; y++) set(wx + lx * l, y, wz + lz * l, AIR);
                set(wx + lx * l, floor, wz + lz * l, pal.floor);
            }
            if (lintel) {
                set(wx + lx * -2, floor + 1, wz + lz * -2, pal.pillar);
                set(wx + lx * 2, floor + 1, wz + lz * 2, pal.pillar);
                BlockState above = get(wx, floor + h + 1, wz);
                if (!above.isAir()) set(wx, floor + h + 1, wz, pal.accent);
            }
        }

        /** The gate: an opening in the outer wall, a styled frame, and a paved, cleared doorstep. */
        void gate() {
            int c = plan.gateCell, side = plan.gateSide;
            VaultPlanner.Room r = plan.roomAt(c);
            int h = Math.min(4, r.height - 1);
            opening(c, side, h, false);
            int bx = x0 + (c % G) * CELL + CELL / 2, bz = z0 + (c / G) * CELL + CELL / 2;
            int dx = VaultPlanner.DX[side], dz = VaultPlanner.DZ[side];
            int wx = bx + dx * (CELL / 2), wz = bz + dz * (CELL / 2);
            int lx = dz != 0 ? 1 : 0, lz = dx != 0 ? 1 : 0;
            for (int out = 1; out <= 3; out++) {
                for (int l = -2; l <= 2; l++) {
                    int x = wx + dx * out + lx * l, z = wz + dz * out + lz * l;
                    for (int y = floor + 1; y <= floor + 4; y++) set(x, y, z, AIR);
                    set(x, floor, z, out == 1 || Math.abs(l) == 2 ? pal.trim : pal.floor);
                    footing(x, z);
                }
            }
            switch (plan.gateStyle) {
                case 0 -> { // Arch: an accent frame and two lanterns.
                    for (int l = -2; l <= 2; l++) set(wx + lx * l, floor + h + 1, wz + lz * l, pal.accent);
                    for (int y = floor + 1; y <= floor + h; y++) {
                        set(wx + lx * -2, y, wz + lz * -2, pal.pillar);
                        set(wx + lx * 2, y, wz + lz * 2, pal.pillar);
                    }
                    set(wx + dx + lx * -2, floor + 1, wz + dz + lz * -2, pal.trim);
                    set(wx + dx + lx * 2, floor + 1, wz + dz + lz * 2, pal.trim);
                    set(wx + dx + lx * -2, floor + 2, wz + dz + lz * -2, pal.lantern);
                    set(wx + dx + lx * 2, floor + 2, wz + dz + lz * 2, pal.lantern);
                }
                case 1 -> { // Portcullis: raised bars hanging in the top of the opening.
                    for (int l = -1; l <= 1; l++) {
                        BlockState bars = VaultDecor.bars(lx != 0);
                        set(wx + lx * l, floor + h, wz + lz * l, bars);
                    }
                    for (int l = -2; l <= 2; l += 4) {
                        for (int y = floor + 1; y <= floor + h + 1; y++) set(wx + lx * l, y, wz + lz * l, pal.accent);
                    }
                }
                default -> { // Pylons: two light-topped pillars at the far end of the doorstep.
                    for (int l = -2; l <= 2; l += 4) {
                        int x = wx + dx * 3 + lx * l, z = wz + dz * 3 + lz * l;
                        for (int y = floor + 1; y <= floor + 3; y++) set(x, y, z, y == floor + 3 ? pal.light : pal.pillar);
                    }
                }
            }
        }

        static final BlockState AIR = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();

        static Direction dir(int side) {
            return switch (side & 3) {
                case 0 -> Direction.NORTH;
                case 1 -> Direction.EAST;
                case 2 -> Direction.SOUTH;
                default -> Direction.WEST;
            };
        }
    }
}
