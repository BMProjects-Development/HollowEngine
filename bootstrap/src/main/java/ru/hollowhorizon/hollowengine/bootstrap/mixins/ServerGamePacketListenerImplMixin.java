package ru.hollowhorizon.hollowengine.bootstrap.mixins;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.RelativeMovement;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.hollowhorizon.hollowengine.bootstrap.impl.BootstrapRuntimeManager;
import ru.hollowhorizon.hollowengine.bootstrap.runtime.RuntimeBridge;
import ru.hollowhorizon.hollowengine.bridge.ScenePlayerPosition;

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerImplMixin implements ScenePlayerPosition.Sender {
    @Shadow public ServerPlayer player;
    @Shadow protected abstract void detectRateSpam();

    @Unique private boolean hollowengine$sceneStep;

    @Inject(method = {"handleInteract", "handlePlayerAction", "handleUseItem", "handleUseItemOn"},
            at = @At(value = "INVOKE", shift = At.Shift.AFTER, target =
                    "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/server/level/ServerLevel;)V"),
            cancellable = true)
    private void hollowengine$interaction(CallbackInfo ci) {
        if (BootstrapRuntimeManager.bridge().blocksGameplayInput(player)) ci.cancel();
    }

    @Override
    public void hollowengine$syncScenePosition() {
        hollowengine$sceneStep = true;
        try {
            player.connection.teleport(player.getX(), player.getY(), player.getZ(),
                    player.getYRot(), player.getXRot(), RelativeMovement.ROTATION);
        } finally {
            hollowengine$sceneStep = false;
        }
    }

    @ModifyArg(method = "teleport(DDDFFLjava/util/Set;)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;send(Lnet/minecraft/network/protocol/Packet;)V"), index = 0)
    private Packet<?> hollowengine$scenePosition(Packet<?> packet) {
        if (!hollowengine$sceneStep || !(packet instanceof ClientboundPlayerPositionPacket position)) return packet;
        hollowengine$sceneStep = false;
        return new ClientboundCustomPayloadPacket(new ScenePlayerPosition(position));
    }

    @WrapOperation(method = "handleInteract", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getBoundingBox()Lnet/minecraft/world/phys/AABB;"))
    private AABB hollowengine$interactReach(Entity target, Operation<AABB> original) {
        return BootstrapRuntimeManager.bridge().colliderReachBounds(player, target, original.call(target));
    }

    @WrapMethod(method = "noBlocksAround")
    private boolean hollowengine$noBlocksAround(Entity entity, Operation<Boolean> original) {
        return original.call(entity) && !BootstrapRuntimeManager.bridge().isSupportedByColliders(entity);
    }

    @Inject(method = "broadcastChatMessage", at = @At("HEAD"), cancellable = true)
    private void hollowengine$onHandleChat(PlayerChatMessage message, CallbackInfo ci) {
        Component content = message.decoratedContent();
        RuntimeBridge.ChatResult result = BootstrapRuntimeManager.bridge().onServerChat(player, content);
        if (result.message() != content) {
            player.server.getPlayerList().getPlayers().forEach(target -> target.sendSystemMessage(result.message()));
            detectRateSpam();
            ci.cancel();
            return;
        }
        if (result.cancelled()) ci.cancel();
    }
}
