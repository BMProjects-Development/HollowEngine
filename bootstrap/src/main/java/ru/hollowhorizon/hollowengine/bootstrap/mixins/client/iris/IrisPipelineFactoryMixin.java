package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.shaderpack.programs.ProgramSet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import ru.hollowhorizon.hollowengine.bootstrap.impl.BootstrapRuntimeManager;

@Mixin(value = Iris.class, remap = false)
public abstract class IrisPipelineFactoryMixin {
    @WrapOperation(method = "createPipeline", at = @At(value = "NEW", target = "net/irisshaders/iris/pipeline/IrisRenderingPipeline"))
    private static IrisRenderingPipeline hollowengine$create(ProgramSet set, Operation<IrisRenderingPipeline> original) {
        return BootstrapRuntimeManager.bridge().irisShaders().create(set, programs -> original.call(programs));
    }
}
