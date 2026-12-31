package ru.hollowhorizon.hollowengine.bridge;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;

/** A continuous scene step carries the same authoritative position and acknowledgement ID as a teleport. */
public record ScenePlayerPosition(ClientboundPlayerPositionPacket position) implements CustomPacketPayload {
    public static final Type<ScenePlayerPosition> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("hollowengine", "scene_player_position"));
    public static final StreamCodec<RegistryFriendlyByteBuf, ScenePlayerPosition> CODEC =
            ClientboundPlayerPositionPacket.STREAM_CODEC.map(ScenePlayerPosition::new, ScenePlayerPosition::position).cast();

    @Override
    public Type<ScenePlayerPosition> type() {
        return TYPE;
    }

    public interface Sender {
        void hollowengine$syncScenePosition();
    }

    public interface Receiver {
        void hollowengine$queuePosition(Player player, ClientboundPlayerPositionPacket position);
        void hollowengine$applyPosition(Player player);
    }
}
