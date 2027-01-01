package ru.hollowhorizon.hollowengine.bridge.client;

import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.jetbrains.annotations.Nullable;

import java.util.function.LongConsumer;

/** Publishes a packed SectionPos to the client thread, including empty builds completed on workers. */
public final class TerrainSectionEvents {
    public static @Nullable LongConsumer onChanged;
    public static @Nullable LightListener onLightChanged;

    public interface LightListener {
        void invalidate(ClientLevel level, LongCollection sections);
    }

    public static void lightChanged(ClientLevel level, LongCollection sections) {
        Minecraft client = Minecraft.getInstance();
        if (!client.isSameThread()) {
            var copy = new LongArrayList(sections);
            client.execute(() -> lightChanged(level, copy));
        } else if (onLightChanged != null) {
            onLightChanged.invalidate(level, sections);
        }
    }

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
