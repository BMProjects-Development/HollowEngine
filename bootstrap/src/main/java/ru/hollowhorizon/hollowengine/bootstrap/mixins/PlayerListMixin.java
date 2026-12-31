package ru.hollowhorizon.hollowengine.bootstrap.mixins;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.resources.ResourceKey;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.hollowhorizon.hollowengine.bootstrap.impl.BootstrapRuntimeManager;

@Mixin(PlayerList.class)
public class PlayerListMixin {
    @Inject(method = "broadcast", at = @At("RETURN"))
    private void hollowengine$worldSound(Player excluded, double x, double y, double z, double range,
                                        ResourceKey<Level> dimension, Packet<?> packet, CallbackInfo ci) {
        if (packet instanceof ClientboundSoundPacket || packet instanceof ClientboundSoundEntityPacket) {
            BootstrapRuntimeManager.bridge().onWorldSound(excluded, x, y, z, range, dimension, packet);
        }
    }

    @Inject(method = "respawn", at = @At("RETURN"))
    private void hollowengine$firePlayerRespawnEvent(ServerPlayer original, boolean returnFromEnd, Entity.RemovalReason removalReason, CallbackInfoReturnable<ServerPlayer> cir) {
        BootstrapRuntimeManager.bridge().onPlayerRespawn(original, returnFromEnd);
    }

    @Inject(method = "sendPlayerPermissionLevel(Lnet/minecraft/server/level/ServerPlayer;)V", at = @At("RETURN"))
    private void hollowengine$firePermissionsChangedEvent(ServerPlayer player, CallbackInfo ci) {
        BootstrapRuntimeManager.bridge().onPlayerPermissionsChanged(player);
    }
}
