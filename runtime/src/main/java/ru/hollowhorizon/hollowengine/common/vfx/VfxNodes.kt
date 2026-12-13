package ru.hollowhorizon.hollowengine.common.vfx

import ru.hollowhorizon.hollowengine.api.SchemaType
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

/** A fresh id for repeatable modules such as forces; readable because it appears in curve property ids. */
fun newVfxNodeId(prefix: String): String = "$prefix-${Integer.toHexString((0..0xFFFFFF).random())}"

/** A node placement inside an effect, using Euler degrees for editor/gizmo interaction. */
@Serializable
@SchemaType
data class VfxTransform(
    val position: Vec3f = Vec3f.ZERO,
    val rotation: Vec3f = Vec3f.ZERO,
    val scale: Vec3f = Vec3f.ONES,
) {
    companion object {
        val IDENTITY = VfxTransform()
    }
}

/**
 * One effect component attached to a [ru.hollowhorizon.hollowengine.common.scene.SceneObject].
 *
 * Concrete specs are registered as regular `@Registerable` / `@Syncable` components in
 * [ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry].
 */
@Serializable
abstract class VfxNodeSpec {
    /** Every expression this node evaluates. */
    open fun expressions(): List<String> = emptyList()
}

/**
 * A node that draws on every particle of the emitter it sits directly under, and once in its own
 * place anywhere else.
 */
interface VfxParticleRendererSpec {
    /** What the node gives each particle it draws; a node drawing itself does not read it. */
    val particle: VfxAppearance

    fun withParticle(particle: VfxAppearance): VfxNodeSpec
}

/**
 * The size, turn and color a renderer gives each particle of its emitter, read again every step for
 * as long as the particle lives. Every renderer on one emitter has its own, so a spark and its glow
 * can differ.
 */
@Serializable
@SchemaType
data class VfxAppearance(
    val size: VfxVec3Value = VfxVec3Value.all(0.25f),
    val uniformSize: Boolean = true,
    val rotation: VfxVec3Value = VfxVec3Value.ZERO,
    val color: VfxColorValue = VfxColorValue.WHITE,
) {
    fun expressions(): List<String> = size.sources() + rotation.sources() + color.sources()
}
