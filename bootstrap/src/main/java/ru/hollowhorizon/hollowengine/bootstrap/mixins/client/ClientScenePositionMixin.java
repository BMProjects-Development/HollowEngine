package ru.hollowhorizon.hollowengine.bootstrap.mixins.client;

import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.hollowhorizon.hollowengine.bridge.ScenePlayerPosition;

// На первый взгляд это, конечно, оверинжиниринг и проще напрямую менять координаты игрока через свои пакеты.
// Но фактически тогда придётся сверять часть логики с `awaitingPositionFromClient`, `awaitingTeleport`, `lastGoodX/Y/Z`  
@Mixin(ClientPacketListener.class)
public abstract class ClientScenePositionMixin implements ScenePlayerPosition.Receiver {
    @Shadow public abstract void handleMovePlayer(ClientboundPlayerPositionPacket packet);

    @Unique private Player hollowengine$actor;
    @Unique private ClientboundPlayerPositionPacket hollowengine$pending;

    @Override
    public void hollowengine$queuePosition(Player player, ClientboundPlayerPositionPacket position) {
        hollowengine$actor = player;
        hollowengine$pending = position;
    }

    @Override
    public void hollowengine$applyPosition(Player player) {
        if (hollowengine$pending == null) return;
        var step = hollowengine$pending;
        boolean samePlayer = player == hollowengine$actor;
        hollowengine$clearPosition();
        if (!samePlayer || player.isRemoved()) return;

        double x = player.xo, y = player.yo, z = player.zo;
        double oldX = player.xOld, oldY = player.yOld, oldZ = player.zOld;
        handleMovePlayer(step);
        player.xo = x;
        player.yo = y;
        player.zo = z;
        player.xOld = oldX;
        player.yOld = oldY;
        player.zOld = oldZ;
    }

    @Inject(method = "handleMovePlayer", at = @At("RETURN"))
    private void hollowengine$onTeleport(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        hollowengine$clearPosition();
    }

    @Inject(method = "handleRespawn", at = @At("RETURN"))
    private void hollowengine$onRespawn(ClientboundRespawnPacket packet, CallbackInfo ci) {
        hollowengine$clearPosition();
    }

    @Unique
    private void hollowengine$clearPosition() {
        hollowengine$actor = null;
        hollowengine$pending = null;
    }
}
