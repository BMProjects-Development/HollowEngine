package ru.hollowhorizon.hollowengine.fabric.internal.accessors;

import net.irisshaders.iris.gl.framebuffer.GlFramebuffer;
import net.irisshaders.iris.gl.texture.DepthBufferFormat;
import net.irisshaders.iris.targets.RenderTarget;
import net.irisshaders.iris.targets.RenderTargets;

import java.util.List;

public interface IrisTargetAccess {
    RenderTarget[] hollowengine$targets();
    List<GlFramebuffer> hollowengine$framebuffers();
    DepthBufferFormat hollowengine$depthFormat();
    void hollowengine$layout(int width, int height, int depth, int version, int translucent, int hand, boolean fullClear);

    int hollowengine$depthAttachment(GlFramebuffer framebuffer);

    interface Framebuffer {
        void hollowengine$select(GlFramebuffer view);
        boolean hollowengine$depthOnly();
    }

    interface Depth {
        void hollowengine$useTexture(int texture);
    }

    interface Composite {
        void hollowengine$refreshSize(RenderTargets targets);
    }

    interface CompositePass {
        String hollowengine$programName();
    }

    interface FinalPass {
        void hollowengine$refreshTargets(RenderTargets targets, int output, int version);
    }

    interface Swap {
        void hollowengine$refreshTarget(RenderTargets targets);
    }

    interface CenterDepth {
        boolean hollowengine$sampled();
        void hollowengine$selectHistory(int texture, boolean sampled);
    }
}
