package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import org.joml.Vector3d;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.hollowhorizon.hollowengine.bridge.client.IrisPreviewScope;
import ru.hollowhorizon.hollowengine.bridge.client.IrisViewUniforms;

@Mixin(targets = "net.irisshaders.iris.uniforms.CameraUniforms$CameraPositionTracker", remap = false)
public abstract class CameraPositionTrackerMixin implements IrisViewUniforms.Slot {
    @Shadow @Final private Vector3d shift;
    @Shadow private Vector3d currentCameraPosition;
    @Shadow private Vector3d currentCameraPositionUnshifted;

    @Shadow private Vector3d previousCameraPosition;
    @Shadow private Vector3d previousCameraPositionUnshifted;

    @Inject(method = "update", at = @At("HEAD"))
    private void hollowengine$restorePosition(CallbackInfo ci) {
        IrisViewUniforms view = IrisPreviewScope.uniforms();
        if (view != null) view.activate(this);
    }

    @Override
    public void hollowengine$exchange(IrisViewUniforms view) {
        IrisViewUniforms.Position state = view.position(this);
        Vector3d current = currentCameraPosition;
        Vector3d previous = previousCameraPosition;
        Vector3d unshifted = currentCameraPositionUnshifted;
        Vector3d previousUnshifted = previousCameraPositionUnshifted;
        currentCameraPosition = state.current;
        previousCameraPosition = state.previous;
        currentCameraPositionUnshifted = state.unshifted;
        previousCameraPositionUnshifted = state.previousUnshifted;
        state.current = current;
        state.previous = previous;
        state.unshifted = unshifted;
        state.previousUnshifted = previousUnshifted;
        double x = shift.x, y = shift.y, z = shift.z;
        shift.set(state.shift);
        state.shift.set(x, y, z);
    }
}
