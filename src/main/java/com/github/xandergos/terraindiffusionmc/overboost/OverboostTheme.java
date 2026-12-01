package com.github.xandergos.terraindiffusionmc.overboost;

/** The four Overboost themes, in the model's one-hot order. */
public enum OverboostTheme {
    CLIFFSIDE_FORTRESS("cliffside_fortress", true),
    MOUNTAIN_TEMPLE("mountain_temple", true),
    VALLEY_BRIDGE("valley_bridge", true),
    UNDERLANDS_RUIN("underlands_ruin", false);

    public final String id;
    /** Surface themes get an A* switchback trail down to a trailhead. */
    public final boolean surface;

    OverboostTheme(String id, boolean surface) {
        this.id = id;
        this.surface = surface;
    }

    public static OverboostTheme byId(String id) {
        for (OverboostTheme t : values()) if (t.id.equals(id)) return t;
        throw new IllegalArgumentException("unknown Overboost theme " + id);
    }

    public String templatePrefix() {
        return "overboost/" + id + "/";
    }
}
