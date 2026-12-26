package ru.hollowhorizon.hollowengine.bridge.client;

import java.util.Map;
import java.util.Set;

/** Sampler assignments supplied by the renderer before it applies them to the GL program. */
public interface ShaderSamplers {
    Holder hollowengine$samplers();

    interface Holder extends ShaderBindingHolder {
        void hollowengine$setLayout(Layout layout);
        Layout hollowengine$layout();
    }

    record Layout(Set<Integer> reserved, Map<Integer, Integer> assignments, Map<String, Integer> textures) {
    }
}
