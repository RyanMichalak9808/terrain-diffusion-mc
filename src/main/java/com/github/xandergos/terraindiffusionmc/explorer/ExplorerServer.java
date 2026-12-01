package com.github.xandergos.terraindiffusionmc.explorer;

import com.github.xandergos.terraindiffusionmc.biome.TerrainBiomeRegistry;
import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.explorer.ExplorerLayers.Layer;
import com.github.xandergos.terraindiffusionmc.pipeline.BiomeClassifier;
import com.github.xandergos.terraindiffusionmc.infinitetensor.FloatTensor;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.pipeline.WorldPipelineModelConfig;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.google.gson.Gson;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Embedded terrain explorer HTTP server. Java port of
 * terrain_diffusion/inference/explorer/server.py.
 *
 * <p>Bound to 127.0.0.1 only. All pipeline calls are routed through
 * LocalTerrainProvider's inference thread for thread safety.
 */
public final class ExplorerServer {

    private static final Logger LOG = LoggerFactory.getLogger(ExplorerServer.class);
    private static final Gson GSON = new Gson();

    private static final String[] CHANNEL_NAMES = {"Elev", "p5", "Temp", "T std", "Precip", "Precip CV"};
    private static final float NATIVE_RESOLUTION = WorldPipelineModelConfig.nativeResolution();

    private static volatile HttpServer SERVER;
    private static volatile int SERVER_PORT = -1;

    private ExplorerServer() {}

    // =========================================================================
    // Lifecycle
    // =========================================================================

    /**
     * Start the server if not already running, reading world height and sea level from
     * {@code server}'s overworld. Returns the port.
     */
    public static synchronized int startIfNotRunning(MinecraftServer server) throws IOException {
        ExplorerWorld.bind(server);
        return startIfNotRunning();
    }

    /**
     * Start the server if not already running. Returns the port.
     */
    public static synchronized int startIfNotRunning() throws IOException {
        if (SERVER != null) return SERVER_PORT;
        int port = TerrainDiffusionConfig.explorerPort();
        InetSocketAddress addr = new InetSocketAddress("127.0.0.1", port);
        HttpServer server = HttpServer.create(addr, 0);
        guard(server.createContext("/", ExplorerServer::handleRoot), port);
        guard(server.createContext("/api/status", ExplorerServer::handleStatus), port);
        guard(server.createContext("/api/seed", ExplorerServer::handleSeed), port);
        guard(server.createContext("/api/new_seed", ExplorerServer::handleNewSeed), port);
        guard(server.createContext("/api/coarse.png", ExplorerServer::handleCoarsePng), port);
        guard(server.createContext("/api/coarse_data.json", ExplorerServer::handleCoarseData), port);
        guard(server.createContext("/api/coarse_stats", ExplorerServer::handleCoarseStats), port);
        guard(server.createContext("/api/detail.png", ExplorerServer::handleDetailPng), port);
        guard(server.createContext("/api/detail_raw", ExplorerServer::handleDetailRaw), port);
        guard(server.createContext("/api/biomes.json", ExplorerServer::handleBiomes), port);
        guard(server.createContext("/api/point", ExplorerServer::handlePoint), port);
        // Single-thread executor matches Python's threaded=False
        server.setExecutor(Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "terrain-explorer-http");
            t.setDaemon(true);
            return t;
        }));
        server.start();
        SERVER = server;
        SERVER_PORT = port;
        LOG.info("Terrain explorer started at http://127.0.0.1:{}", port);
        return port;
    }

    // =========================================================================
    // Request guard: the explorer is bound to 127.0.0.1, but any web page the player has open can
    // still send requests to it. Reject requests whose Host is not this machine (DNS rebinding) and
    // state-changing requests (POST, which can change the world seed) that do not come from the
    // explorer page itself.
    // =========================================================================

    private static void guard(com.sun.net.httpserver.HttpContext context, int port) {
        context.getFilters().add(new com.sun.net.httpserver.Filter() {
            @Override
            public void doFilter(HttpExchange ex, Chain chain) throws IOException {
                String rejection = rejectionReason(
                        ex.getRequestMethod(),
                        ex.getRequestHeaders().getFirst("Host"),
                        ex.getRequestHeaders().getFirst("Origin"),
                        port);
                if (rejection != null) {
                    LOG.warn("Terrain explorer rejected {} {}: {}", ex.getRequestMethod(), ex.getRequestURI().getPath(), rejection);
                    sendError(ex, 403, rejection);
                    return;
                }
                chain.doFilter(ex);
            }

            @Override
            public String description() {
                return "Local-origin guard";
            }
        });
    }

    /** Returns why a request must be refused, or null when it may proceed. Package-private for tests. */
    static String rejectionReason(String method, String host, String origin, int port) {
        if (host == null || !isLocalAuthority(host, port)) {
            return "Host must be localhost:" + port;
        }
        boolean safeMethod = "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method);
        if (safeMethod) {
            // A cross-site GET can only read through CORS, which this server never grants.
            return null;
        }
        if (origin == null) {
            return "Origin header required";
        }
        String prefix = "http://";
        if (!origin.startsWith(prefix) || !isLocalAuthority(origin.substring(prefix.length()), port)) {
            return "cross-origin request refused";
        }
        return null;
    }

    private static boolean isLocalAuthority(String authority, int port) {
        String a = authority.trim().toLowerCase(java.util.Locale.ROOT);
        return a.equals("localhost:" + port) || a.equals("127.0.0.1:" + port) || a.equals("[::1]:" + port);
    }

    public static synchronized void stop() {
        if (SERVER != null) {
            SERVER.stop(0);
            SERVER = null;
            SERVER_PORT = -1;
            ExplorerWorld.unbind();
            synchronized (ExplorerServer.class) {
                lastDetailKey = null;
                lastDetail = null;
            }
            LOG.info("Terrain explorer stopped.");
        }
    }

    public static boolean isRunning() {
        return SERVER != null;
    }

    public static int getPort() {
        return SERVER_PORT;
    }

    // =========================================================================
    // Handlers — direct port of server.py routes
    // =========================================================================

    /** GET / → serve index.html */
    private static void handleRoot(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("GET")) { send405(ex); return; }
        try (InputStream in = ExplorerServer.class.getResourceAsStream(
                "/assets/terrain-diffusion-mc/explorer/index.html")) {
            if (in == null) {
                sendError(ex, 404, "index.html not found");
                return;
            }
            byte[] body = in.readAllBytes();
            ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
        } finally {
            ex.close();
        }
    }

    /** GET /api/status → {seed, channels, native_resolution, scale} */
    private static void handleStatus(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("GET")) { send405(ex); return; }
        try {
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("seed", Long.toUnsignedString(LocalTerrainProvider.getSeed()));
            resp.put("channels", Arrays.asList(CHANNEL_NAMES));
            resp.put("native_resolution", NATIVE_RESOLUTION);
            resp.put("scale", WorldScaleManager.getCurrentScale());
            // Map ↔ world: one native pixel is blocks_per_pixel blocks; one coarse cell is
            // coarse_cell_pixels native pixels. Block X = column, block Z = row.
            resp.put("blocks_per_pixel", ExplorerWorld.blocksPerPixel());
            resp.put("coarse_cell_pixels", ExplorerWorld.coarseCellPixels());
            resp.put("sea_level", ExplorerWorld.seaLevel());
            resp.put("min_y", ExplorerWorld.minY());
            resp.put("max_y", ExplorerWorld.maxY());
            resp.put("legends", ExplorerLayers.heatLegends());
            sendJson(ex, 200, resp);
        } catch (Exception e) {
            sendError(ex, 500, e.getMessage());
        }
    }

    /** POST /api/seed body={seed:int} → {seed} */
    private static void handleSeed(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("POST")) { send405(ex); return; }
        try {
            String body = readBody(ex, 1024);
            @SuppressWarnings("unchecked")
            Map<String, Object> data = GSON.fromJson(body, Map.class);
            if (!data.containsKey("seed")) { sendError(ex, 400, "seed required"); return; }
            long newSeed = ((Number) data.get("seed")).longValue();
            LocalTerrainProvider.changeSeedFromExplorer(newSeed);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("seed", Long.toUnsignedString(LocalTerrainProvider.getSeed()));
            sendJson(ex, 200, resp);
        } catch (Exception e) {
            sendError(ex, 400, e.getMessage());
        }
    }

    /** POST /api/new_seed → {seed} */
    private static void handleNewSeed(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("POST")) { send405(ex); return; }
        try {
            long newSeed = LocalTerrainProvider.generateRandomSeedFromExplorer();
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("seed", Long.toUnsignedString(newSeed));
            sendJson(ex, 200, resp);
        } catch (Exception e) {
            sendError(ex, 400, e.getMessage());
        }
    }

    /**
     * GET /api/coarse.png — port of coarse_png() + _coarse_channel().
     * Query params: channel, ci0, ci1, cj0, cj1, ch{0,2,3,4,5}_min/max
     * Response headers: X-Vmin, X-Vmax
     */
    private static void handleCoarsePng(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("GET")) { send405(ex); return; }
        try {
            Map<String, String> q = parseQuery(ex.getRequestURI());
            int channel = getInt(q, "channel", 0);
            int ci0 = getInt(q, "ci0", -50), ci1 = getInt(q, "ci1", 50);
            int cj0 = getInt(q, "cj0", -50), cj1 = getInt(q, "cj1", 50);
            checkCoarseWindow(ci0, ci1, cj0, cj1);
            int H = ci1 - ci0, W = cj1 - cj0;

            if (q.containsKey("layer")) {
                Layer layer = Layer.parse(q.get("layer"), Layer.BIOME);
                float[][] all = coarseAll(ci0, ci1, cj0, cj1);
                int[] rgb = new int[H * W];
                if (layer == Layer.BIOME) {
                    short[] biomes = coarseBiomes(ci0, ci1, cj0, cj1, all);
                    for (int i = 0; i < H * W; i++) rgb[i] = ExplorerLayers.biomeColor(biomes[i]);
                } else {
                    float[] src = layer == Layer.ELEVATION ? all[0] : layer == Layer.TEMPERATURE ? all[2] : all[4];
                    for (int i = 0; i < H * W; i++) rgb[i] = ExplorerLayers.heatColor(layer, src[i]);
                }
                boolean[] mask = filterMask(q, all, H * W);
                if (mask != null) {
                    for (int i = 0; i < H * W; i++) if (!mask[i]) rgb[i] = dim(rgb[i]);
                }
                sendPng(ex, rgbToPng(rgb, H, W));
                return;
            }

            float[] data = coarseChannel(ci0, ci1, cj0, cj1, channel);

            // Precipitation: log1p(max(v,0)) before normalizing (matches Python)
            float[] display = data.clone();
            if (channel == 4) {
                for (int i = 0; i < display.length; i++)
                    display[i] = (float) Math.log1p(Math.max(0f, display[i]));
            }
            float vmin = nanMin(display), vmax = nanMax(display);
            if (vmax == vmin) vmax = vmin + 1f;

            // Viridis colormap
            float[][] rgba = new float[4][H * W];
            for (int i = 0; i < H * W; i++) {
                float t = (display[i] - vmin) / (vmax - vmin);
                float[] rgb = Colormaps.viridis(clamp01(t));
                rgba[0][i] = rgb[0]; rgba[1][i] = rgb[1]; rgba[2][i] = rgb[2]; rgba[3][i] = 1f;
            }

            // Optional filter: dim non-matching pixels to 30% (matches Python rgba[~mask, :3] *= 0.3)
            int[] filterChs = {0, 2, 3, 4, 5};
            boolean filterActive = false;
            for (int ch : filterChs) {
                if (q.containsKey("ch" + ch + "_min") || q.containsKey("ch" + ch + "_max")) {
                    filterActive = true; break;
                }
            }
            if (filterActive) {
                boolean[] mask = new boolean[H * W];
                Arrays.fill(mask, true);
                for (int ch : filterChs) {
                    Float lo = getFloat(q, "ch" + ch + "_min");
                    Float hi = getFloat(q, "ch" + ch + "_max");
                    if (lo == null && hi == null) continue;
                    float[] chData = coarseChannel(ci0, ci1, cj0, cj1, ch);
                    for (int i = 0; i < H * W; i++) {
                        if (lo != null && chData[i] < lo) mask[i] = false;
                        if (hi != null && chData[i] > hi) mask[i] = false;
                    }
                }
                for (int i = 0; i < H * W; i++) {
                    if (!mask[i]) {
                        rgba[0][i] *= 0.3f; rgba[1][i] *= 0.3f; rgba[2][i] *= 0.3f;
                    }
                }
            }

            byte[] png = toPng(rgba, H, W);
            ex.getResponseHeaders().set("Content-Type", "image/png");
            ex.getResponseHeaders().set("X-Vmin", String.format("%.3f", vmin));
            ex.getResponseHeaders().set("X-Vmax", String.format("%.3f", vmax));
            ex.getResponseHeaders().set("Access-Control-Expose-Headers", "X-Vmin, X-Vmax");
            ex.sendResponseHeaders(200, png.length);
            ex.getResponseBody().write(png);
        } catch (Exception e) {
            LOG.error("coarse.png error", e);
            sendError(ex, 400, e.getMessage());
        } finally {
            ex.close();
        }
    }

    /**
     * GET /api/coarse_data.json — port of coarse_data().
     * Returns all 6 channel values as 2D arrays for client-side hover.
     */
    private static void handleCoarseData(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("GET")) { send405(ex); return; }
        try {
            Map<String, String> q = parseQuery(ex.getRequestURI());
            int ci0 = getInt(q, "ci0", -50), ci1 = getInt(q, "ci1", 50);
            int cj0 = getInt(q, "cj0", -50), cj1 = getInt(q, "cj1", 50);
            checkCoarseWindow(ci0, ci1, cj0, cj1);
            int H = ci1 - ci0, W = cj1 - cj0;

            float[][] all = coarseAll(ci0, ci1, cj0, cj1);
            Map<String, Object> channels = new LinkedHashMap<>();
            for (int ch = 0; ch < CHANNEL_NAMES.length; ch++) {
                channels.put(CHANNEL_NAMES[ch], roundedGrid(all[ch], H, W, 2));
            }
            short[] biomes = coarseBiomes(ci0, ci1, cj0, cj1, all);
            List<List<Integer>> biomeGrid = new ArrayList<>(H);
            List<List<Integer>> yGrid = new ArrayList<>(H);
            for (int r = 0; r < H; r++) {
                List<Integer> br = new ArrayList<>(W), yr = new ArrayList<>(W);
                for (int c = 0; c < W; c++) {
                    br.add((int) biomes[r * W + c]);
                    yr.add(ExplorerWorld.surfaceY(all[0][r * W + c]));
                }
                biomeGrid.add(br);
                yGrid.add(yr);
            }
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("ci0", ci0); resp.put("ci1", ci1);
            resp.put("cj0", cj0); resp.put("cj1", cj1);
            resp.put("channels", channels);
            resp.put("biome", biomeGrid);
            resp.put("surface_y", yGrid);
            sendJson(ex, 200, resp);
        } catch (Exception e) {
            sendError(ex, 400, e.getMessage());
        }
    }

    /** GET /api/coarse_stats — port of coarse_stats(). */
    private static void handleCoarseStats(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("GET")) { send405(ex); return; }
        try {
            Map<String, String> q = parseQuery(ex.getRequestURI());
            int ci0 = getInt(q, "ci0", -50), ci1 = getInt(q, "ci1", 50);
            int cj0 = getInt(q, "cj0", -50), cj1 = getInt(q, "cj1", 50);

            Map<String, Object> stats = new LinkedHashMap<>();
            for (int ch = 0; ch < CHANNEL_NAMES.length; ch++) {
                float[] data = coarseChannel(ci0, ci1, cj0, cj1, ch);
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("name", CHANNEL_NAMES[ch]);
                entry.put("min", round3(nanMin(data)));
                entry.put("max", round3(nanMax(data)));
                stats.put(String.valueOf(ch), entry);
            }
            sendJson(ex, 200, stats);
        } catch (Exception e) {
            sendError(ex, 400, e.getMessage());
        }
    }

    /**
     * GET /api/detail.png — the close-up map, one native pipeline pixel per image pixel.
     * Query params: ci, cj, detail_size, pan_i, pan_j,
     * mode = biome (default) | elevation | temperature | humidity | relief
     */
    private static void handleDetailPng(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("GET")) { send405(ex); return; }
        try {
            Map<String, String> q = parseQuery(ex.getRequestURI());
            String mode = q.getOrDefault("mode", "biome");
            DetailData d = detail(q);
            int H = d.H, W = d.W, n = H * W;
            int[] rgb = new int[n];
            if (mode.equals("relief")) {
                float[][] relief = ReliefMap.getReliefMap(d.elev, H, W, 90.0);
                for (int i = 0; i < n; i++) {
                    rgb[i] = (to255(relief[0][i]) << 16) | (to255(relief[1][i]) << 8) | to255(relief[2][i]);
                }
            } else {
                Layer layer = Layer.parse(mode, Layer.BIOME);
                for (int r = 0; r < H; r++) {
                    for (int c = 0; c < W; c++) {
                        int i = r * W + c;
                        boolean land = d.elev[i] >= 0f;
                        int color;
                        float light;
                        if (layer == Layer.BIOME) {
                            color = ExplorerLayers.biomeColor(d.biome[i]);
                            // Relief shading on land, and a dark line where two biomes meet, so
                            // neighbouring biomes with similar catalog colours still read apart.
                            light = land ? 0.45f + 0.75f * d.shade[i] : 1f;
                            short b = d.biome[i];
                            if ((c + 1 < W && d.biome[i + 1] != b) || (r + 1 < H && d.biome[i + W] != b)) {
                                light *= 0.55f;
                            }
                        } else {
                            float v = layer == Layer.ELEVATION ? d.elev[i]
                                    : layer == Layer.TEMPERATURE ? d.temp[i] : d.precip[i];
                            color = ExplorerLayers.heatColor(layer, v);
                            light = land ? 0.8f + 0.3f * d.shade[i] : 1f;
                        }
                        rgb[i] = shadeRgb(color, light);
                    }
                }
            }
            sendPng(ex, rgbToPng(rgb, H, W));
        } catch (Exception e) {
            LOG.error("detail.png error", e);
            sendError(ex, 400, e.getMessage());
        } finally {
            ex.close();
        }
    }

    /**
     * GET /api/detail_raw — per-pixel values of the close-up for the hover readout.
     * Binary, little-endian, in this order (see the X-Layout header):
     * temperature f32 (°C), rainfall f32 (mm/yr), elevation i16 (m), surface Y i16, biome index u16.
     * Headers: X-Height, X-Width, X-Origin-I, X-Origin-J (top-left native pixel).
     */
    private static void handleDetailRaw(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("GET")) { send405(ex); return; }
        try {
            DetailData d = detail(parseQuery(ex.getRequestURI()));
            int n = d.H * d.W;
            ByteBuffer buf = ByteBuffer.allocate(n * (4 + 4 + 2 + 2 + 2)).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < n; i++) buf.putFloat(d.temp[i]);
            for (int i = 0; i < n; i++) buf.putFloat(d.precip[i]);
            for (int i = 0; i < n; i++) buf.putShort((short) Math.max(-32768, Math.min(32767, (int) Math.floor(d.elev[i]))));
            for (int i = 0; i < n; i++) buf.putShort(d.surfaceY[i]);
            for (int i = 0; i < n; i++) buf.putShort(d.biome[i]);
            byte[] payload = buf.array();

            ex.getResponseHeaders().set("Content-Type", "application/octet-stream");
            ex.getResponseHeaders().set("X-Height", String.valueOf(d.H));
            ex.getResponseHeaders().set("X-Width", String.valueOf(d.W));
            ex.getResponseHeaders().set("X-Origin-I", String.valueOf(d.i0));
            ex.getResponseHeaders().set("X-Origin-J", String.valueOf(d.j0));
            ex.getResponseHeaders().set("X-Layout", "temp:f32,precip:f32,elev:i16,y:i16,biome:u16");
            ex.sendResponseHeaders(200, payload.length);
            ex.getResponseBody().write(payload);
        } catch (Exception e) {
            LOG.error("detail_raw error", e);
            sendError(ex, 400, e.getMessage());
        } finally {
            ex.close();
        }
    }

    /** GET /api/biomes.json → [{index, key, name, kind, color}] for every active biome. */
    private static void handleBiomes(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("GET")) { send405(ex); return; }
        try {
            sendJson(ex, 200, ExplorerLayers.biomeList());
        } catch (Exception e) {
            sendError(ex, 500, e.getMessage());
        }
    }

    /**
     * GET /api/point?x=&z= — what a player would find at block (x, z): biome, elevation, the
     * ground Y, and a teleport command with a safe Y. Uses the same pipeline data, height
     * conversion and biome rules as world generation.
     */
    private static void handlePoint(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("GET")) { send405(ex); return; }
        try {
            Map<String, String> q = parseQuery(ex.getRequestURI());
            int x = getInt(q, "x", 0), z = getInt(q, "z", 0);
            int s = ExplorerWorld.blocksPerPixel();
            int ni = Math.floorDiv(z, s), nj = Math.floorDiv(x, s);
            int R = 16, size = 2 * R;
            int i0 = ni - R, j0 = nj - R;
            float[][] out = LocalTerrainProvider.getPipelineData(i0 - 1, j0 - 1, i0 + size + 1, j0 + size + 1, true);
            int P = size + 2;
            float[] elevP = out[0];
            float[] elev = new float[size * size];
            float[] climate = new float[5 * size * size];
            cropPadded(elevP, out[1], P, size, size, elev, climate);
            short[] biomes = BiomeClassifier.classify(elev, climate, i0 * s + s / 2, j0 * s + s / 2,
                    elevP, size, size, ExplorerWorld.nativeResolution(), s);

            int ci = R * size + R;
            int pr = R + 1, pc = R + 1; // centre in the padded grid
            float maxNearby = -Float.MAX_VALUE;
            for (int dr = -1; dr <= 1; dr++)
                for (int dc = -1; dc <= 1; dc++)
                    maxNearby = Math.max(maxNearby, elevP[(pr + dr) * P + pc + dc]);
            // Slope factor exactly as LocalTerrainProvider#addElevationNoise computes it.
            float gx = 0, gy = 0;
            float[] kx = {-1, 0, 1, -2, 0, 2, -1, 0, 1}, ky = {-1, -2, -1, 0, 0, 0, 1, 2, 1};
            for (int k = 0; k < 9; k++) {
                float v = elevP[(pr - 1 + k / 3) * P + pc - 1 + k % 3];
                gx += v * kx[k]; gy += v * ky[k];
            }
            float grad = (float) Math.sqrt(gx * gx + gy * gy) / 8f;
            float sf = Math.min(1f, grad / 40f);
            sf = sf * sf * (float) Math.sqrt(sf);

            float elevM = elev[ci];
            short biome = biomes[ci];
            int groundY = ExplorerWorld.surfaceY(elevM);
            int tpY = ExplorerWorld.teleportY(maxNearby, sf);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("x", x);
            resp.put("z", z);
            resp.put("biome", (int) biome);
            resp.put("biome_key", TerrainBiomeRegistry.instance().keyForIndex(biome));
            resp.put("biome_name", ExplorerLayers.biomeName(TerrainBiomeRegistry.instance().keyForIndex(biome)));
            resp.put("biome_color", ExplorerLayers.hex(ExplorerLayers.biomeColor(biome)));
            resp.put("elevation_m", Math.round(elevM));
            resp.put("under_water", elevM < 0f);
            resp.put("surface_y", groundY);
            resp.put("temperature_c", Math.round(climate[ci] * 10f) / 10.0);
            resp.put("rainfall_mm", Math.round(climate[2 * size * size + ci]));
            resp.put("tp_y", tpY);
            resp.put("tp", "/tp " + x + " " + tpY + " " + z);
            sendJson(ex, 200, resp);
        } catch (Exception e) {
            LOG.error("point error", e);
            sendError(ex, 400, e.getMessage());
        }
    }

    // =========================================================================
    // Close-up data, shared by detail.png and detail_raw (the page asks for both).
    // =========================================================================

    private record DetailKey(long seed, int scale, int i0, int j0, int size) {}

    private static final class DetailData {
        int H, W, i0, j0;
        float[] elev, temp, precip, shade;
        short[] biome, surfaceY;
    }

    private static DetailKey lastDetailKey;
    private static DetailData lastDetail;

    private static synchronized DetailData detail(Map<String, String> q) throws Exception {
        int ci         = getInt(q, "ci", 0);
        int cj         = getInt(q, "cj", 0);
        int size       = getInt(q, "detail_size", 1024);
        int panI       = getInt(q, "pan_i", 0);
        int panJ       = getInt(q, "pan_j", 0);
        if (size < 16 || size > 2048) throw new IllegalArgumentException("detail_size must be 16..2048");
        int cell = ExplorerWorld.coarseCellPixels();
        int i0 = ci * cell + panI - size / 2;
        int j0 = cj * cell + panJ - size / 2;
        int s = ExplorerWorld.blocksPerPixel();
        DetailKey key = new DetailKey(LocalTerrainProvider.getSeed(), s, i0, j0, size);
        if (key.equals(lastDetailKey) && lastDetail != null) return lastDetail;

        int H = size, W = size, P = size + 2, n = H * W;
        float[][] out = LocalTerrainProvider.getPipelineData(i0 - 1, j0 - 1, i0 + size + 1, j0 + size + 1, true);
        float[] elevP = out[0];
        DetailData d = new DetailData();
        d.H = H; d.W = W; d.i0 = i0; d.j0 = j0;
        d.elev = new float[n];
        float[] climate = new float[5 * n];
        cropPadded(elevP, out[1], P, H, W, d.elev, climate);
        d.temp = Arrays.copyOfRange(climate, 0, n);
        d.precip = Arrays.copyOfRange(climate, 2 * n, 3 * n);
        // Pixel (r, c) is native pixel (i0 + r, j0 + c), i.e. blocks [(i0 + r) * s, (i0 + r + 1) * s).
        d.biome = BiomeClassifier.classify(d.elev, climate, i0 * s + s / 2, j0 * s + s / 2,
                elevP, H, W, ExplorerWorld.nativeResolution(), s);
        d.shade = ExplorerLayers.hillshade(elevP, H, W, ExplorerWorld.nativeResolution());
        d.surfaceY = new short[n];
        for (int i = 0; i < n; i++) d.surfaceY[i] = (short) ExplorerWorld.surfaceY(d.elev[i]);
        lastDetailKey = key;
        lastDetail = d;
        return d;
    }

    /** Splits padded pipeline output ((H+2) x (W+2)) into the inner elevation and 5-channel climate. */
    private static void cropPadded(float[] elevP, float[] climP, int P, int H, int W, float[] elev, float[] climate) {
        int pn = P * P, n = H * W;
        for (int r = 0; r < H; r++) {
            for (int c = 0; c < W; c++) {
                int src = (r + 1) * P + c + 1, dst = r * W + c;
                elev[dst] = elevP[src];
                if (climP != null) {
                    for (int ch = 0; ch < 5; ch++) climate[ch * n + dst] = climP[ch * pn + src];
                }
            }
        }
    }

    // =========================================================================
    // Coarse channel helper — port of _coarse_channel() in server.py
    // =========================================================================

    /**
     * Return the given channel of the coarse map in real units.
     * Channels 0 and 1: undo signed-sqrt (sign(v) * v^2).
     */
    private static float[] coarseChannel(int ci0, int ci1, int cj0, int cj1, int channel) throws Exception {
        FloatTensor slice = LocalTerrainProvider.getPipelineCoarse(ci0, cj0, ci1, cj1);
        int H = ci1 - ci0, W = cj1 - cj0;
        float[] result = new float[H * W];
        for (int i = 0; i < H * W; i++) {
            float w   = slice.data[6 * H * W + i];
            float raw = (w > 1e-8f) ? slice.data[channel * H * W + i] / w : 0f;
            // Channels 0 (elev) and 1 (p5): signed-sqrt → real units via sign(v)*v^2
            result[i] = (channel <= 1) ? (float) (Math.signum(raw) * raw * raw) : raw;
        }
        return result;
    }

    /** Largest coarse window the page may ask for, in cells per side. */
    private static final int MAX_COARSE_SIDE = 512;

    private static void checkCoarseWindow(int ci0, int ci1, int cj0, int cj1) {
        if (ci1 <= ci0 || cj1 <= cj0 || ci1 - ci0 > MAX_COARSE_SIDE || cj1 - cj0 > MAX_COARSE_SIDE) {
            throw new IllegalArgumentException("bad coarse window");
        }
    }

    /** All six coarse channels in real units from one slice: [channel][row * W + col]. */
    private static float[][] coarseAll(int ci0, int ci1, int cj0, int cj1) throws Exception {
        FloatTensor slice = LocalTerrainProvider.getPipelineCoarse(ci0, cj0, ci1, cj1);
        int n = (ci1 - ci0) * (cj1 - cj0);
        float[][] out = new float[6][n];
        for (int i = 0; i < n; i++) {
            float w = slice.data[6 * n + i];
            for (int ch = 0; ch < 6; ch++) {
                float raw = (w > 1e-8f) ? slice.data[ch * n + i] / w : 0f;
                out[ch][i] = (ch <= 1) ? (float) (Math.signum(raw) * raw * raw) : raw;
            }
        }
        return out;
    }

    /**
     * One biome per coarse cell, from the climate the coarse map holds (the same inputs the
     * game's far lookups use, see LocalTerrainProvider#approximateHeightmap). The whole window is
     * classified in one pass, each cell sampling the world-space noise fields at its centre block.
     */
    private static short[] coarseBiomes(int ci0, int ci1, int cj0, int cj1, float[][] all) {
        int H = ci1 - ci0, W = cj1 - cj0, n = H * W;
        int cellBlocks = ExplorerWorld.coarseCellPixels() * ExplorerWorld.blocksPerPixel();
        float pixelSizeM = ExplorerWorld.nativeResolution() * ExplorerWorld.coarseCellPixels();
        float[] climate = new float[5 * n];
        System.arraycopy(all[2], 0, climate, 0, n);
        System.arraycopy(all[3], 0, climate, n, n);
        System.arraycopy(all[4], 0, climate, 2 * n, n);
        System.arraycopy(all[5], 0, climate, 3 * n, n);
        float[] padded = new float[(H + 2) * (W + 2)];
        for (int r = 0; r < H + 2; r++) {
            int sr = Math.max(0, Math.min(H - 1, r - 1));
            for (int c = 0; c < W + 2; c++) {
                padded[r * (W + 2) + c] = all[0][sr * W + Math.max(0, Math.min(W - 1, c - 1))];
            }
        }
        return BiomeClassifier.classify(all[0], climate,
                ci0 * cellBlocks + cellBlocks / 2, cj0 * cellBlocks + cellBlocks / 2,
                padded, H, W, pixelSizeM, cellBlocks);
    }

    /** The sidebar filter: false where a cell falls outside any active channel range, or null when no filter is set. */
    private static boolean[] filterMask(Map<String, String> q, float[][] all, int n) {
        boolean[] mask = null;
        for (int ch : new int[]{0, 2, 3, 4, 5}) {
            Float lo = getFloat(q, "ch" + ch + "_min");
            Float hi = getFloat(q, "ch" + ch + "_max");
            if (lo == null && hi == null) continue;
            if (mask == null) { mask = new boolean[n]; Arrays.fill(mask, true); }
            for (int i = 0; i < n; i++) {
                if (lo != null && all[ch][i] < lo) mask[i] = false;
                if (hi != null && all[ch][i] > hi) mask[i] = false;
            }
        }
        return mask;
    }

    private static int dim(int rgb) {
        return shadeRgb(rgb, 0.3f);
    }

    private static int shadeRgb(int rgb, float k) {
        int r = Math.min(255, Math.round(((rgb >> 16) & 0xFF) * k));
        int g = Math.min(255, Math.round(((rgb >> 8) & 0xFF) * k));
        int b = Math.min(255, Math.round((rgb & 0xFF) * k));
        return (r << 16) | (g << 8) | b;
    }

    private static int to255(float v) {
        return (int) (clamp01(v) * 255f + 0.5f);
    }

    private static byte[] rgbToPng(int[] rgb, int H, int W) throws IOException {
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        img.setRGB(0, 0, W, H, rgb, 0, W);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }

    private static void sendPng(HttpExchange ex, byte[] png) throws IOException {
        ex.getResponseHeaders().set("Content-Type", "image/png");
        ex.sendResponseHeaders(200, png.length);
        ex.getResponseBody().write(png);
    }

    // =========================================================================
    // PNG rendering
    // =========================================================================

    /** Encode RGBA channels (float[4][H*W]) to a PNG byte array. */
    private static byte[] toPng(float[][] rgba, int H, int W) throws IOException {
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        for (int r = 0; r < H; r++) {
            for (int c = 0; c < W; c++) {
                int idx = r * W + c;
                int ri = (int) (clamp01(rgba[0][idx]) * 255f + 0.5f);
                int gi = (int) (clamp01(rgba[1][idx]) * 255f + 0.5f);
                int bi = (int) (clamp01(rgba[2][idx]) * 255f + 0.5f);
                int ai = (int) (clamp01(rgba[3][idx]) * 255f + 0.5f);
                img.setRGB(c, r, (ai << 24) | (ri << 16) | (gi << 8) | bi);
            }
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }

    // =========================================================================
    // HTTP utilities
    // =========================================================================

    private static void sendJson(HttpExchange ex, int status, Object obj) throws IOException {
        byte[] body = GSON.toJson(obj).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(body); }
        ex.close();
    }

    private static void sendError(HttpExchange ex, int status, String msg) throws IOException {
        Map<String, String> err = new HashMap<>();
        err.put("error", msg != null ? msg : "unknown error");
        sendJson(ex, status, err);
    }

    private static void send405(HttpExchange ex) throws IOException {
        sendError(ex, 405, "Method Not Allowed");
    }

    private static String readBody(HttpExchange ex, int maxBytes) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            byte[] buf = in.readNBytes(maxBytes);
            return new String(buf, StandardCharsets.UTF_8);
        }
    }

    private static Map<String, String> parseQuery(URI uri) {
        Map<String, String> map = new HashMap<>();
        String rawQuery = uri.getRawQuery();
        if (rawQuery == null || rawQuery.isEmpty()) return map;
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq >= 0) {
                map.put(pair.substring(0, eq), pair.substring(eq + 1));
            } else {
                map.put(pair, "");
            }
        }
        return map;
    }

    // =========================================================================
    // Math utilities
    // =========================================================================

    private static float nanMin(float[] arr) {
        float min = Float.MAX_VALUE;
        for (float v : arr) if (!Float.isNaN(v) && v < min) min = v;
        return min == Float.MAX_VALUE ? 0f : min;
    }

    private static float nanMax(float[] arr) {
        float max = -Float.MAX_VALUE;
        for (float v : arr) if (!Float.isNaN(v) && v > max) max = v;
        return max == -Float.MAX_VALUE ? 0f : max;
    }

    private static float clamp01(float v) {
        return Math.min(1f, Math.max(0f, v));
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }

    /** Rounded 2-D list for coarse_data JSON (np.round equivalent). */
    private static List<List<Double>> roundedGrid(float[] flat, int H, int W, int decimals) {
        double factor = Math.pow(10, decimals);
        List<List<Double>> grid = new ArrayList<>(H);
        for (int r = 0; r < H; r++) {
            List<Double> row = new ArrayList<>(W);
            for (int c = 0; c < W; c++) {
                row.add(Math.round(flat[r * W + c] * factor) / factor);
            }
            grid.add(row);
        }
        return grid;
    }

    private static int getInt(Map<String, String> q, String key, int def) {
        String v = q.get(key);
        if (v == null) return def;
        try { return Integer.parseInt(v); } catch (NumberFormatException e) { return def; }
    }

    private static Float getFloat(Map<String, String> q, String key) {
        String v = q.get(key);
        if (v == null) return null;
        try { return Float.parseFloat(v); } catch (NumberFormatException e) { return null; }
    }
}
