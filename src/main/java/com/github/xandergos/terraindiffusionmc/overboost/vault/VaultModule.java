package com.github.xandergos.terraindiffusionmc.overboost.vault;

/**
 * The underground module set for Abyssal Vaults. Each module fills a footprint of 1x1, 1x2 or 2x2
 * vault cells (a cell is 7x7 blocks, walls shared with the neighbour), or is a corridor cell.
 *
 * <p>{@code minHeight} is the smallest room height (floor to ceiling) the module needs and
 * {@code height} the one it prefers; the assembler lowers it to whatever the cavern leaves open.
 * {@code leaf} modules like dead ends (one door), {@code through} modules like two or more.</p>
 */
public enum VaultModule {
    // 2x2 hubs
    GREAT_HALL(Shape.BIG, 7, 10, false, true),
    FLOODED_HALL(Shape.BIG, 6, 8, false, true),
    MUSHROOM_GROVE(Shape.BIG, 6, 9, false, true),
    THRONE_ROOM(Shape.BIG, 7, 10, true, false),
    COLLAPSED_HALL(Shape.BIG, 6, 9, false, true),
    CHAPTER_HOUSE(Shape.BIG, 7, 11, false, true),

    // 1x2 rooms
    GALLERY(Shape.LONG, 5, 7, false, true),
    LIBRARY(Shape.LONG, 5, 7, true, true),
    CRYPT(Shape.LONG, 5, 6, true, true),
    FORGE(Shape.LONG, 5, 7, true, true),
    BARRACKS(Shape.LONG, 5, 6, true, false),
    PRISON(Shape.LONG, 5, 6, true, false),
    ORE_STORE(Shape.LONG, 5, 6, true, false),
    AQUEDUCT(Shape.LONG, 5, 7, false, true),

    // 1x1 rooms
    TREASURY(Shape.SMALL, 5, 7, true, false),
    SHRINE(Shape.SMALL, 5, 7, true, false),
    OSSUARY(Shape.SMALL, 5, 6, true, false),
    WELL(Shape.SMALL, 5, 7, false, true),
    CISTERN(Shape.SMALL, 5, 6, false, true),
    GEODE_NOOK(Shape.SMALL, 5, 6, true, false),
    STOREROOM(Shape.SMALL, 5, 6, true, false),
    ALCHEMY(Shape.SMALL, 5, 6, true, false),
    WATCHTOWER(Shape.SMALL, 9, 13, false, true),
    CROSSING(Shape.SMALL, 5, 8, false, true),
    ROTUNDA(Shape.SMALL, 6, 8, false, true),
    SCULK_NOOK(Shape.SMALL, 5, 6, true, false),
    LANTERN_ROOM(Shape.SMALL, 5, 7, false, true),
    MAP_ROOM(Shape.SMALL, 5, 6, true, false),

    // corridors
    CORRIDOR(Shape.CORRIDOR, 4, 5, false, true),
    COLONNADE(Shape.CORRIDOR, 5, 6, false, true),
    CHASM_BRIDGE(Shape.CORRIDOR, 5, 6, false, true),
    RUINED_PASSAGE(Shape.CORRIDOR, 4, 5, false, true);

    public enum Shape {
        SMALL(1, 1), LONG(1, 2), BIG(2, 2), CORRIDOR(1, 1);
        public final int w, d;

        Shape(int w, int d) {
            this.w = w;
            this.d = d;
        }
    }

    public final Shape shape;
    public final int minHeight, height;
    public final boolean leaf, through;

    VaultModule(Shape shape, int minHeight, int height, boolean leaf, boolean through) {
        this.shape = shape;
        this.minHeight = minHeight;
        this.height = height;
        this.leaf = leaf;
        this.through = through;
    }

    public String id() {
        return name().toLowerCase();
    }
}
