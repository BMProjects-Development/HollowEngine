package ru.hollowhorizon.hollowengine.client.render.decals

import com.mojang.blaze3d.platform.GlStateManager
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.AbstractTexture
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite
import net.minecraft.resources.ResourceLocation
import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.render.FrameStorage
import ru.hollowhorizon.hollowengine.client.render.plainUnpack
import ru.hollowhorizon.hollowengine.client.textures.SceneTextures
import ru.hollowhorizon.hollowengine.client.textures.TextureBudgets
import ru.hollowhorizon.hollowengine.common.models.MaterialInstance
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.textures.TextureSource

/** One sampler for both light cookies and material channels, populated before any receiver draw. */
internal class ProjectionAtlas : AutoCloseable {
    private class Image(val source: AbstractTexture, val id: Int, val region: AtlasRegion, val hdr: Boolean) {
        var seen = 0L
        var revision = Long.MIN_VALUE
        var dirty = true
    }

    private val images = linkedMapOf<ResourceLocation, Image>()
    private val storage = FrameStorage.Entry(::dispose)
    private var texture = 0
    private var read = 0
    private var draw = 0
    private var layout: ProjectionLayout? = null
    private var repack = false
    private var generation = 0L
    private var resources = Long.MIN_VALUE
    private var requested = false
    val bytes get() = layout?.bytes ?: 0L
    var copies = 0
        private set

    fun begin() {
        generation++
        copies = 0
        requested = false
        if (resources != SceneTextures.generation) {
            images.clear()
            resources = SceneTextures.generation
        }
    }

    fun image(owner: SceneObject, source: TextureSource, width: Int, height: Int): AtlasRegion? {
        val location = SceneTextures.resolve(owner, source, width, height) ?: return null
        val version = SceneTextures.version(location) ?: if (source is TextureSource.Output) TickHandler.renderFrame else 0L
        val hdr = source is TextureSource.Output && source.output == MaterialInstance.EMISSION
        return image(location, version, hdr)
    }

    fun image(location: ResourceLocation, revision: Long, hdr: Boolean): AtlasRegion? {
        val existing = images[location]
        if (existing != null && existing.seen == generation) return existing.region
        val entry = if (existing != null && existing.revision == revision && existing.hdr == hdr) existing
        else lookup(location, existing, hdr) ?: return null
        if (entry.revision != revision) entry.dirty = true
        entry.revision = revision
        entry.seen = generation
        requested = true
        return entry.region
    }

    private fun lookup(location: ResourceLocation, existing: Image?, hdr: Boolean): Image? {
        // A lazy TextureManager load may itself bind the source on the host's current unit.
        val previous = glGetInteger(GL_TEXTURE_BINDING_2D)
        try {
            val source = Minecraft.getInstance().textureManager.getTexture(location)
            if (source === MissingTextureAtlasSprite.getTexture()) return null
            val id = source.id
            if (id <= 0) return null
            if (existing != null && existing.source === source && existing.id == id && existing.hdr == hdr) return existing
            glBindTexture(GL_TEXTURE_2D, id)
            val width = glGetTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_WIDTH)
            val height = glGetTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_HEIGHT)
            if (width <= 0 || height <= 0) return null
            repack = true
            val nearest = glGetTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER) == GL_NEAREST
            return Image(source, id, AtlasRegion(width, height, hdr, nearest), hdr).also { images[location] = it }
        } finally {
            GlStateManager._bindTexture(previous)
            glBindTexture(GL_TEXTURE_2D, previous)
        }
    }

    fun finish() {
        if (!requested) return
        storage.touch()
        if (images.values.removeIf { it.seen != generation }) repack = true
        val entries = images.values
        val next = if (!repack) checkNotNull(layout) else ProjectionLayout.pack(
            entries.map { it.region }, glGetInteger(GL_MAX_TEXTURE_SIZE), glGetInteger(GL_MAX_ARRAY_TEXTURE_LAYERS),
            entries.any { it.hdr }, TextureBudgets.PROJECTION_ATLAS,
        )
        if (repack || entries.any { it.dirty }) {
            transfer {
                if (layout != next) plainUnpack { allocate(next) }
                for (entry in entries) {
                    if (repack || entry.dirty) copy(entry)
                    entry.dirty = false
                }
            }
            repack = false
        }
        for (entry in entries) entry.region.publish()
    }

    private inline fun transfer(body: () -> Unit) {
        val source = glGetInteger(GL_READ_FRAMEBUFFER_BINDING)
        val target = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING)
        val bound = glGetInteger(GL_TEXTURE_BINDING_2D_ARRAY)
        val scissor = glIsEnabled(GL_SCISSOR_TEST)
        val srgb = glIsEnabled(GL_FRAMEBUFFER_SRGB)
        try {
            if (read == 0) {
                read = glGenFramebuffers()
                draw = glGenFramebuffers()
            }
            GlStateManager._glBindFramebuffer(GL_READ_FRAMEBUFFER, read)
            GlStateManager._glBindFramebuffer(GL_DRAW_FRAMEBUFFER, draw)
            if (scissor) GlStateManager._disableScissorTest()
            if (srgb) glDisable(GL_FRAMEBUFFER_SRGB)
            body()
        } finally {
            glFramebufferTexture(GL_READ_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, 0, 0)
            glFramebufferTexture(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, 0, 0)
            GlStateManager._glBindFramebuffer(GL_READ_FRAMEBUFFER, source)
            GlStateManager._glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target)
            if (scissor) GlStateManager._enableScissorTest()
            if (srgb) glEnable(GL_FRAMEBUFFER_SRGB)
            glBindTexture(GL_TEXTURE_2D_ARRAY, bound)
        }
    }

    private fun allocate(size: ProjectionLayout) {
        if (texture == 0) texture = glGenTextures()
        glBindTexture(GL_TEXTURE_2D_ARRAY, texture)
        val format = if (size.hdr) GL_RGBA16F else GL_RGBA8
        for (level in 0..size.levels) {
            glTexImage3D(GL_TEXTURE_2D_ARRAY, level, format, maxOf(1, size.width shr level),
                maxOf(1, size.height shr level), size.layers, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0L)
        }
        for (level in size.levels + 1..(layout?.levels ?: 0)) {
            glTexImage3D(GL_TEXTURE_2D_ARRAY, level, format, 0, 0, 0, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0L)
        }
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAX_LEVEL, size.levels)
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        layout = size
    }

    private fun copy(image: Image) {
        copies++
        val r = image.region
        glFramebufferTexture2D(GL_READ_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, image.id, 0)
        var x = 0
        var y = 0
        var w = r.width
        var h = r.height
        for (level in 0..r.levels) {
            val left = r.x shr level
            val top = r.y shr level
            val width = r.tileWidth shr level
            val height = r.tileHeight shr level
            glFramebufferTextureLayer(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, texture, level, r.layer)
            glBlitFramebuffer(x, y, x + w, y + h, left, top, left + width, top + height, GL_COLOR_BUFFER_BIT, GL_LINEAR)
            if (level == r.levels) break
            glFramebufferTextureLayer(GL_READ_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, texture, level, r.layer)
            x = left
            y = top
            w = width
            h = height
        }
    }

    val activeTexture get() = if (requested) texture else 0

    override fun close() {
        storage.forget()
        dispose()
    }

    private fun dispose() {
        images.clear()
        if (texture != 0) glDeleteTextures(texture)
        if (read != 0) glDeleteFramebuffers(read)
        if (draw != 0) glDeleteFramebuffers(draw)
        texture = 0
        read = 0
        draw = 0
        layout = null
        requested = false
    }
}
