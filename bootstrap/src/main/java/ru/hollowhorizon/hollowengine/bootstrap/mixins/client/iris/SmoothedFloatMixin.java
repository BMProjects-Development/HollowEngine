package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import net.irisshaders.iris.uniforms.transforms.SmoothedFloat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.hollowhorizon.hollowengine.bridge.client.IrisPreviewScope;
import ru.hollowhorizon.hollowengine.bridge.client.IrisViewUniforms;

@Mixin(value = SmoothedFloat.class, remap = false)
public abstract class SmoothedFloatMixin implements IrisViewUniforms.Slot {
    @Shadow private float accumulator;
    @Shadow private boolean hasInitialValue;

    @Inject(method = "update", at = @At("HEAD"))
    private void hollowengine$restoreSmoothing(CallbackInfo ci) {
        IrisViewUniforms view = IrisPreviewScope.uniforms();
        if (view != null) view.activate(this);
    }

    @Override
    public void hollowengine$exchange(IrisViewUniforms view) {
        IrisViewUniforms.Smoothing state = view.smoothing(this);
        float value = accumulator;
        boolean initialized = hasInitialValue;
        accumulator = state.value;
        hasInitialValue = state.initialized;
        state.value = value;
        state.initialized = initialized;
    }
}
