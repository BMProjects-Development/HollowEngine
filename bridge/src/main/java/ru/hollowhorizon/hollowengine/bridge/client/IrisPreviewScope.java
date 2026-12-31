package ru.hollowhorizon.hollowengine.bridge.client;

import net.irisshaders.iris.pipeline.WorldRenderingPipeline;

/** Iris's pipeline lookup resolves to the auxiliary view only on the thread drawing it. */
public final class IrisPreviewScope {
    private static final ThreadLocal<WorldRenderingPipeline> ACTIVE = new ThreadLocal<>();

    private static final ThreadLocal<IrisViewUniforms> UNIFORMS = new ThreadLocal<>();
    private static long pass;

    private IrisPreviewScope() {}

    public static WorldRenderingPipeline current() {
        return ACTIVE.get();
    }

    public static IrisViewUniforms uniforms() {
        return UNIFORMS.get();
    }

    public static long pass() {
        return uniforms() == null ? 0L : pass;
    }

    public static void bind(WorldRenderingPipeline pipeline, IrisViewUniforms uniforms) {
        if (uniforms != null) {
            UNIFORMS.set(uniforms);
            pass++;
        }
        ACTIVE.set(pipeline);
    }

    public static void clear() {
        IrisViewUniforms view = uniforms();
        ACTIVE.remove();
        UNIFORMS.remove();
        if (view != null) view.restore();
    }
}
