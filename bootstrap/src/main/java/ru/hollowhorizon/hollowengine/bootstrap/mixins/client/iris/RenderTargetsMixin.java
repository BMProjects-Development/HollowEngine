package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import net.irisshaders.iris.gl.framebuffer.GlFramebuffer;
import net.irisshaders.iris.gl.texture.DepthBufferFormat;
import net.irisshaders.iris.targets.DepthTexture;
import net.irisshaders.iris.targets.RenderTarget;
import net.irisshaders.iris.targets.RenderTargets;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisTargetAccess;

import java.util.List;

@Mixin(value = RenderTargets.class, remap = false)
public abstract class RenderTargetsMixin implements IrisTargetAccess {
    @Shadow @Final private RenderTarget[] targets;
    @Shadow @Final private List<GlFramebuffer> ownedFramebuffers;
    @Shadow @Final private DepthTexture noTranslucents;
    @Shadow @Final private DepthTexture noHand;
    @Shadow @Final private GlFramebuffer noTranslucentsDestFb;
    @Shadow @Final private GlFramebuffer noHandDestFb;
    @Shadow private int cachedWidth;
    @Shadow private int cachedHeight;
    @Shadow private DepthBufferFormat currentDepthFormat;
    @Shadow private boolean translucentDepthDirty;
    @Shadow private boolean handDepthDirty;
    @Unique private boolean hollowengine$playerTranslucentDirty;
    @Unique private boolean hollowengine$playerHandDirty;
    @Unique private int hollowengine$playerDepth;
    @Unique private int hollowengine$playerDepthVersion;
    @Shadow private boolean fullClearRequired;
    @Shadow private int currentDepthTexture;
    @Shadow private int cachedDepthBufferVersion;

    @Override
    public RenderTarget[] hollowengine$targets() {
        return targets;
    }

    @Override
    public List<GlFramebuffer> hollowengine$framebuffers() {
        return ownedFramebuffers;
    }

    @Override
    public DepthBufferFormat hollowengine$depthFormat() {
        return currentDepthFormat;
    }

    @Override
    public void hollowengine$layout(int width, int height, int depth, int version, int translucent, int hand, boolean fullClear) {
        if (translucent == 0) {
            translucentDepthDirty = hollowengine$playerTranslucentDirty;
            handDepthDirty = hollowengine$playerHandDirty;
            depth = hollowengine$playerDepth;
            version = hollowengine$playerDepthVersion;
        } else {
            hollowengine$playerDepth = currentDepthTexture;
            hollowengine$playerDepthVersion = cachedDepthBufferVersion;
            hollowengine$playerTranslucentDirty = translucentDepthDirty;
            hollowengine$playerHandDirty = handDepthDirty;
            translucentDepthDirty = false;
            handDepthDirty = false;
        }
        ((IrisTargetAccess.Depth) noTranslucents).hollowengine$useTexture(translucent);
        ((IrisTargetAccess.Depth) noHand).hollowengine$useTexture(hand);
        cachedWidth = width;
        cachedHeight = height;
        cachedDepthBufferVersion = version;
        currentDepthTexture = depth;
        fullClearRequired = fullClear;
    }

    @Override
    public int hollowengine$depthAttachment(GlFramebuffer fb) {
        if (fb == noHandDestFb) return noHand.getTextureId();
        if (fb == noTranslucentsDestFb) return noTranslucents.getTextureId();
        return fb.hasDepthAttachment() ? currentDepthTexture : 0;
    }
}
