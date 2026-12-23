package ru.hollowhorizon.hollowengine.fabric.internal.rendering

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap
import net.irisshaders.iris.gl.framebuffer.GlFramebuffer
import org.lwjgl.opengl.GL30
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisTargetAccess

/** Many Iris programs draw to the same attachment list. Build one FBO per distinct layout in the view. */
internal class IrisViewFramebuffers(private val access: IrisTargetAccess) : AutoCloseable {
    private data class Layout(val colors: List<Int>, val depth: Int, val depthOnly: Boolean)

    private val cache = mutableMapOf<Layout, GlFramebuffer>()
    private val sources = mutableListOf<GlFramebuffer>()
    private val buffers = mutableListOf<GlFramebuffer>()
    private var bound = false

    fun bind(textures: Int2IntOpenHashMap): Boolean {
        val owned = access.`hollowengine$framebuffers`()
        if (sources != owned) {
            close()
            for (fb in owned) {
                val colors = buildList {
                    while (true) {
                        val original = fb.getColorAttachment(size)
                        if (original == 0) break
                        val replacement = textures.get(original)
                        if (replacement == 0) return false
                        add(replacement)
                    }
                }
                val layout = Layout(colors, access.`hollowengine$depthAttachment`(fb),
                    (fb as IrisTargetAccess.Framebuffer).`hollowengine$depthOnly`())
                buffers += cache.getOrPut(layout) { create(layout) ?: return false }
                sources += fb
            }
        }
        for (i in sources.indices) {
            (sources[i] as IrisTargetAccess.Framebuffer).`hollowengine$select`(buffers[i])
        }
        bound = true
        return true
    }

    private fun create(layout: Layout): GlFramebuffer? {
        val fb = GlFramebuffer()
        try {
            layout.colors.forEachIndexed(fb::addColorAttachment)
            if (layout.depth != 0) fb.addDepthAttachment(layout.depth)
            if (layout.depthOnly) {
                fb.noDrawBuffers()
            } else {
                fb.drawBuffers(IntArray(layout.colors.size) { it })
                fb.readBuffer(0)
            }
            if (fb.status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                fb.destroy()
                return null
            }
            return fb
        } catch (failure: Throwable) {
            fb.destroy()
            throw failure
        }
    }

    fun unbind(textures: Int2IntOpenHashMap, depth: Int) {
        if (!bound) return
        bound = false
        for (fb in sources) (fb as IrisTargetAccess.Framebuffer).`hollowengine$select`(null)
        val owned = access.`hollowengine$framebuffers`()
        if (sources == owned) return

        for (fb in owned) {
            if (fb in sources) continue
            var index = 0
            while (true) {
                val texture = fb.getColorAttachment(index)
                if (texture == 0) break
                val player = textures.get(texture)
                if (player != 0) fb.addColorAttachment(index, player)
                index++
            }
            if (fb.hasDepthAttachment()) fb.addDepthAttachment(depth)
        }
    }

    override fun close() {
        cache.values.forEach { it.destroy() }
        cache.clear()
        sources.clear()
        buffers.clear()
    }
}
