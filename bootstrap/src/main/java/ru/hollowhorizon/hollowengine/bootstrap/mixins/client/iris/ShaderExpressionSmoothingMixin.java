package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import net.irisshaders.iris.parsing.SmoothFloat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.hollowhorizon.hollowengine.bridge.client.IrisPreviewScope;
import ru.hollowhorizon.hollowengine.bridge.client.IrisViewUniforms;

/** The shader pack's smooth() expressions use a separate accumulator from Iris's built-in uniforms. */
@Mixin(value = SmoothFloat.class, remap = false)
public abstract class ShaderExpressionSmoothingMixin implements IrisViewUniforms.Slot {
    @Shadow private float accumulator;
    @Shadow private boolean hasInitialValue;

    @Inject(method = "updateAndGet", at = @At("HEAD"))
    private void hollowengine$restoreSmoothing(CallbackInfoReturnable<Float> ci) {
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
