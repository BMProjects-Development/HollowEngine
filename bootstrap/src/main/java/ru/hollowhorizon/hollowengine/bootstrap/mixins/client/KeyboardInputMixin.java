package ru.hollowhorizon.hollowengine.bootstrap.mixins.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.Input;
import net.minecraft.client.player.KeyboardInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.hollowhorizon.hollowengine.bootstrap.impl.BootstrapRuntimeManager;

@Mixin(KeyboardInput.class)
public abstract class KeyboardInputMixin extends Input {
    @Inject(method = "tick", at = @At("TAIL"))
    private void hollowengine$filterMovement(CallbackInfo ci) {
        var player = Minecraft.getInstance().player;
        if (player == null || !BootstrapRuntimeManager.bridge().blocksGameplayInput(player)) return;
        forwardImpulse = leftImpulse = 0f;
        up = down = left = right = jumping = shiftKeyDown = false;
    }
}
