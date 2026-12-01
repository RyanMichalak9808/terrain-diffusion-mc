package com.github.xandergos.terraindiffusionmc.twinscroll;

import ai.onnxruntime.OrtSession;
import ai.onnxruntime.providers.OrtCUDAProviderOptions;
import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.overboost.Overboost;
import com.github.xandergos.terraindiffusionmc.underlands.Turbine;

/**
 * TwinScroll: the umbrella that owns every custom TTD ONNX model (the "channels"), separate from the
 * three terrain diffusion models that {@code OnnxModel}/{@code PipelineModels} run.
 *
 * <p>TwinScroll decides how a channel's ONNX Runtime session is placed on the GPU: device, CUDA
 * allocator arena strategy and the DirectML fallback, all configured under {@code twinscroll.*}.
 * It only builds {@link OrtSession.SessionOptions}; native library loading and the pinned
 * ONNX Runtime 1.18 / cuDNN 8.9.7 stack stay in the guarded {@code OnnxModel} and build files.</p>
 *
 * <p>Channels:</p>
 * <ul>
 *   <li>{@link Channel#TURBINE} ({@code turbine_v1.onnx}): the per-chunk FP32 graph for 3D
 *   {@code cave_density} and the ore motherlode noise, see {@link Turbine}.</li>
 *   <li>{@link Channel#OVERBOOST} ({@code overboost_v1.onnx}): the FP32 mega-structure blueprint model,
 *   see {@link Overboost}. Loaded on first use, kept resident (never offloaded).</li>
 * </ul>
 */
public final class TwinScroll {

    private TwinScroll() {
    }

    /** The custom model channels TwinScroll routes. */
    public enum Channel {
        TURBINE("turbine_v1.onnx", "cave density and ore motherlode noise"),
        OVERBOOST("overboost_v1.onnx", "mega-structure blueprints");

        public final String modelFile;
        public final String purpose;

        Channel(String modelFile, String purpose) {
            this.modelFile = modelFile;
            this.purpose = purpose;
        }
    }

    /**
     * Adds the best GPU execution provider this build has to {@code opts}: CUDA (with the TwinScroll
     * arena settings), else DirectML, else nothing.
     *
     * @return {@code "CUDA"}, {@code "DirectML"} or {@code null} when no GPU provider is available
     */
    public static String addGpuProvider(OrtSession.SessionOptions opts) {
        int device = TerrainDiffusionConfig.twinScrollDeviceId();
        try {
            OrtCUDAProviderOptions cuda = new OrtCUDAProviderOptions(device);
            cuda.add("arena_extend_strategy", TerrainDiffusionConfig.twinScrollArenaExtendStrategy());
            cuda.add("do_copy_in_default_stream", "1");
            opts.addCUDA(cuda);
            cuda.close();
            return "CUDA";
        } catch (Throwable t) {
            try {
                opts.addDirectML(device);
                return "DirectML";
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    /** One line for {@code /td-status}. */
    public static String status() {
        return "twinscroll[turbine=" + Turbine.status() + " {" + Turbine.stats() + "}, overboost=" + Overboost.status() + " {" + Overboost.stats() + "}]";
    }
}
