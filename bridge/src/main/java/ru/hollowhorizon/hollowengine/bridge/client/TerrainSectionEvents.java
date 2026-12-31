package ru.hollowhorizon.hollowengine.bridge.client;

import net.minecraft.client.Minecraft;
import org.jetbrains.annotations.Nullable;

import java.util.function.LongConsumer;

/** Publishes a packed SectionPos to the client thread, including empty builds completed on workers. */
public final class TerrainSectionEvents {
    public static @Nullable LongConsumer onChanged;

    private TerrainSectionEvents() {}

    public static void changed(long position) {
        Minecraft client = Minecraft.getInstance();
        if (!client.isSameThread()) {
            client.execute(() -> changed(position));
        } else if (onChanged != null) {
            onChanged.accept(position);
        }
    }
}
