package ru.hollowhorizon.hollowengine.client.render

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.utils.rl

/**
 * Identifies an ordered rendering pass inside a [RenderFrame].
 *
 * Engine passes are spaced by 1000 so addons can insert custom passes between them with
 * [RenderPasses.before] / [RenderPasses.after] or explicit [order] values.
 */
data class RenderPass(
    val id: ResourceLocation,
    val order: Int,
    val requiresSceneCopy: Boolean = false,
    val allowInPreview: Boolean = true,
) : Comparable<RenderPass> {
    override fun compareTo(other: RenderPass): Int =
        order.compareTo(other.order).takeIf { it != 0 } ?: id.compareTo(other.id)
}

/**
 * Extensible registry of rendering passes executed by [RenderFrame].
 */
object RenderPasses {
    private val passes = LinkedHashMap<ResourceLocation, RenderPass>()
    private var sortedSnapshot: List<RenderPass>? = null

    val SKY: RenderPass = registerBuiltin("hollowengine:sky", 1000, allowInPreview = false)
    val OPAQUE: RenderPass = registerBuiltin("hollowengine:opaque", 2000)
    val DECAL: RenderPass = registerBuiltin("hollowengine:decal", 3000)
    val SURFACE: RenderPass = registerBuiltin("hollowengine:surface", 4000)
    val TRANSLUCENT: RenderPass = registerBuiltin("hollowengine:translucent", 5000)
    val VOLUME: RenderPass = registerBuiltin("hollowengine:volume", 5500)
    val GLOW: RenderPass = registerBuiltin("hollowengine:glow", 6000)
    val OVERLAY: RenderPass = registerBuiltin("hollowengine:overlay", 7000)
    val POST: RenderPass = registerBuiltin("hollowengine:post", 8000, requiresSceneCopy = true, allowInPreview = false)

    private fun registerBuiltin(
        id: String,
        order: Int,
        requiresSceneCopy: Boolean = false,
        allowInPreview: Boolean = true,
    ): RenderPass = RenderPass(id.rl, order, requiresSceneCopy, allowInPreview).also {
        passes[it.id] = it
        sortedSnapshot = null
    }

    /** Registers a custom render pass. Closing the returned handle unregisters it. */
    fun register(pass: RenderPass): AutoCloseable {
        require(passes.putIfAbsent(pass.id, pass) == null) { "Duplicate render pass: ${pass.id}" }
        sortedSnapshot = null
        return AutoCloseable {
            if (passes.remove(pass.id, pass)) sortedSnapshot = null
        }
    }

    /** Creates a pass ordered immediately before [anchor] by [offset]. */
    fun before(
        anchor: RenderPass,
        id: ResourceLocation,
        offset: Int = 10,
        requiresSceneCopy: Boolean = false,
        allowInPreview: Boolean = anchor.allowInPreview,
    ): RenderPass {
        require(offset > 0) { "Pass offset must be positive: $offset" }
        return RenderPass(id, anchor.order - offset, requiresSceneCopy, allowInPreview)
    }

    /** Creates a pass ordered immediately after [anchor] by [offset]. */
    fun after(
        anchor: RenderPass,
        id: ResourceLocation,
        offset: Int = 10,
        requiresSceneCopy: Boolean = false,
        allowInPreview: Boolean = anchor.allowInPreview,
    ): RenderPass {
        require(offset > 0) { "Pass offset must be positive: $offset" }
        return RenderPass(id, anchor.order + offset, requiresSceneCopy, allowInPreview)
    }

    fun find(id: ResourceLocation): RenderPass? = passes[id]

    fun all(): List<RenderPass> = sortedSnapshot ?: passes.values.sorted().also { sortedSnapshot = it }
}
