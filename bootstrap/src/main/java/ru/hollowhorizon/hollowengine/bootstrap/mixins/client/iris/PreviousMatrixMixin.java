package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.hollowhorizon.hollowengine.bridge.client.IrisPreviewScope;
import ru.hollowhorizon.hollowengine.bridge.client.IrisViewUniforms;

@Mixin(targets = "net.irisshaders.iris.uniforms.MatrixUniforms$Previous", remap = false)
public abstract class PreviousMatrixMixin implements IrisViewUniforms.Slot {
    @Shadow private Matrix4f previous;

    @Inject(method = "get()Lorg/joml/Matrix4fc;", at = @At("HEAD"))
    private void hollowengine$restoreMatrix(CallbackInfoReturnable<Matrix4fc> ci) {
        IrisViewUniforms view = IrisPreviewScope.uniforms();
        if (view != null) view.activate(this);
    }

    @Override
    public void hollowengine$exchange(IrisViewUniforms view) {
        previous = view.exchangeMatrix(this, previous);
    }
}
