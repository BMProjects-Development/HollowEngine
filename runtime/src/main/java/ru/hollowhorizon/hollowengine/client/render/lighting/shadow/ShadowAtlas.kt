package ru.hollowhorizon.hollowengine.client.render.lighting.shadow

import com.mojang.blaze3d.platform.GlStateManager
import org.lwjgl.opengl.GL33.*
import java.util.BitSet

internal class ShadowTile(
    private val atlas: ShadowAtlas, val x: Int, val y: Int, val layer: Int, val size: Int, val overlay: Boolean,
) {
    fun bind() = atlas.bind(this)
    fun release() = atlas.free(this)
}

/** A page is a square grid of minimum-resolution tiles. Coordinates survive growth of the array. */
internal class ShadowPages(val pageSize: Int, val minSize: Int, val maxPages: Int) {
    private val width = pageSize / minSize
    private val cells = width * width
    private val occupied = BitSet()
    private val free = IntArray(maxPages) { cells }
    val capacity = cells * maxPages
    val used get() = occupied.cardinality()

    init {
        require(minSize > 0 && pageSize % minSize == 0 && maxPages > 0)
    }

    fun allocate(size: Int): Int {
        require(size in minSize..pageSize && size % minSize == 0 && pageSize % size == 0)
        val span = size / minSize
        for (page in 0 until maxPages) {
            if (free[page] < span * span) continue
            for (row in 0 until width step span) {
                val start = page * cells + row * width
                for (offset in start until start + width step span) {
                    if (occupied[offset]) continue
                    var available = true
                    for (dy in 0 until span) {
                        val index = offset + dy * width
                        if (occupied.nextSetBit(index) in index until index + span) {
                            available = false
                            break
                        }
                    }
                    if (!available) continue
                    mark(offset, span, true)
                    return offset
                }
            }
        }
        return -1
    }

    private fun mark(offset: Int, span: Int, value: Boolean) {
        for (dy in 0 until span) {
            val index = offset + dy * width
            occupied.set(index, index + span, value)
        }
        free[offset / cells] += if (value) -span * span else span * span
    }

    fun free(offset: Int, size: Int) = mark(offset, size / minSize, false)
    fun x(offset: Int) = offset % width * minSize
    fun y(offset: Int) = offset % cells / width * minSize
    fun layer(offset: Int) = offset / cells
    fun offset(tile: ShadowTile) = tile.layer * cells + tile.y / minSize * width + tile.x / minSize
}

/** One depth array for both cached terrain and composited faces. No allocation until the first bake. */
internal class ShadowAtlas : AutoCloseable {
    private var pages = ShadowPages(PAGE, MIN_SIZE, 1)
    private var overlayPixels = 0
    val capacity get() = pages.maxPages * PAGE * PAGE
    val baseBudget get() = capacity * 3 / 4
    val limit get() = pages.maxPages
    private var read = 0
    private var draw = 0
    private var layers = 0
    var texture = 0
        private set
    val bytes get() = layers * PAGE * PAGE * Float.SIZE_BYTES

    fun resize(pageCount: Int) {
        check(pages.used == 0)
        close()
        pages = ShadowPages(PAGE, MIN_SIZE, pageCount)
    }

    fun allocate(size: Int, overlay: Boolean = false): ShadowTile? {
        // Never allow early dynamic draws to starve a later light of its static map.
        if (overlay && overlayPixels + size * size > capacity - baseBudget) return null
        val offset = pages.allocate(size)
        if (offset < 0) return null
        if (overlay) overlayPixels += size * size
        return ShadowTile(this, pages.x(offset), pages.y(offset), pages.layer(offset), size, overlay)
    }

    fun free(tile: ShadowTile) {
        if (tile.overlay) overlayPixels -= tile.size * tile.size
        pages.free(pages.offset(tile), tile.size)
    }

    private fun attach(target: Int, id: Int, image: Int, layer: Int) {
        GlStateManager._glBindFramebuffer(target, id)
        glFramebufferTextureLayer(target, GL_DEPTH_ATTACHMENT, image, 0, layer)
    }

    private fun ensure(layer: Int) {
        if (layer < layers) return
        val next = maxOf(layer + 1, minOf(limit, layers * 2))
        val image = glGenTextures()
        val previous = glGetInteger(GL_TEXTURE_BINDING_2D_ARRAY)
        glBindTexture(GL_TEXTURE_2D_ARRAY, image)
        glTexImage3D(GL_TEXTURE_2D_ARRAY, 0, GL_DEPTH_COMPONENT32F, PAGE, PAGE, next, 0, GL_DEPTH_COMPONENT, GL_FLOAT, 0L)
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_COMPARE_MODE, GL_COMPARE_REF_TO_TEXTURE)
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_COMPARE_FUNC, GL_LEQUAL)
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAX_LEVEL, 0)
        glBindTexture(GL_TEXTURE_2D_ARRAY, previous)
        if (draw == 0) {
            read = glGenFramebuffers()
            draw = glGenFramebuffers()
            for (id in intArrayOf(read, draw)) {
                attach(GL_FRAMEBUFFER, id, image, 0)
                glDrawBuffer(GL_NONE)
                glReadBuffer(GL_NONE)
                check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE) { "Incomplete local shadow atlas" }
            }
        }
        if (texture != 0) {
            GlStateManager._disableScissorTest()
            for (i in 0 until layers) {
                attach(GL_READ_FRAMEBUFFER, read, texture, i)
                attach(GL_DRAW_FRAMEBUFFER, draw, image, i)
                glBlitFramebuffer(0, 0, PAGE, PAGE, 0, 0, PAGE, PAGE, GL_DEPTH_BUFFER_BIT, GL_NEAREST)
            }
            attach(GL_READ_FRAMEBUFFER, read, image, 0)
            glDeleteTextures(texture)
        }
        texture = image
        layers = next
    }

    fun bind(dest: ShadowTile) {
        ensure(dest.layer)
        attach(GL_DRAW_FRAMEBUFFER, draw, texture, dest.layer)
        GlStateManager._viewport(dest.x, dest.y, dest.size, dest.size)
        GlStateManager._enableScissorTest()
        GlStateManager._scissorBox(dest.x, dest.y, dest.size, dest.size)
        GlStateManager._enableDepthTest()
        GlStateManager._depthMask(true)
        GlStateManager._depthFunc(GL_LEQUAL)
        GlStateManager._disableBlend()
        GlStateManager._colorMask(false, false, false, false)
    }

    fun restore(base: ShadowTile, live: ShadowTile) {
        bind(live)
        attach(GL_READ_FRAMEBUFFER, read, texture, base.layer)
        glBlitFramebuffer(
            base.x, base.y, base.x + base.size, base.y + base.size,
            live.x, live.y, live.x + live.size, live.y + live.size, GL_DEPTH_BUFFER_BIT, GL_NEAREST,
        )
    }

    override fun close() {
        if (read != 0) glDeleteFramebuffers(read)
        if (draw != 0) glDeleteFramebuffers(draw)
        if (texture != 0) glDeleteTextures(texture)
        read = 0
        draw = 0
        texture = 0
        layers = 0
    }

    companion object {
        const val MIN_SIZE = 128
        const val PAGE = 1024
        const val PAGE_MIB = PAGE * PAGE * Float.SIZE_BYTES / (1024 * 1024)
    }
}
