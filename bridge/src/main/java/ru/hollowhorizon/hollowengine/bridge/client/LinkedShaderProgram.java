package ru.hollowhorizon.hollowengine.bridge.client;

import com.mojang.logging.LogUtils;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.util.function.IntConsumer;
import java.util.function.IntFunction;

/** The linked handle and uniform updates always belong to the same program. */
public record LinkedShaderProgram(int id, @Nullable Runnable bindings) {
    private static final Logger LOGGER = LogUtils.getLogger();

    /** Takes both handles and releases whichever the host does not adopt. Its constructor resolves required uniforms. */
    public <T extends ShaderBindingHolder> T createHost(
            String name, int original, IntFunction<T> create, IntConsumer release
    ) {
        int retained = 0;
        try {
            T host = create.apply(id);
            host.hollowengine$setBindings(bindings);
            retained = id;
            return host;
        } catch (RuntimeException failure) {
            if (id == original) throw failure;
            LOGGER.warn("Could not construct the patched interface for {}. Using its original program.", name, failure);
            T host = create.apply(original);
            retained = original;
            return host;
        } finally {
            if (id != retained) release.accept(id);
            if (original != id && original != retained) release.accept(original);
        }
    }
}
