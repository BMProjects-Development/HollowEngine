package ru.hollowhorizon.hollowengine.client.render

import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.colliders.ColliderDebugRenderer
import ru.hollowhorizon.hollowengine.client.decals.DecalExtents
import ru.hollowhorizon.hollowengine.client.decals.DecalGround
import ru.hollowhorizon.hollowengine.client.decals.DecalGuidePart
import ru.hollowhorizon.hollowengine.client.decals.DecalShapes
import ru.hollowhorizon.hollowengine.client.models.internal.v2.links
import ru.hollowhorizon.hollowengine.client.models.internal.v2.resolveIkNodeMatrix
import ru.hollowhorizon.hollowengine.client.utils.math.asMatrix4f
import ru.hollowhorizon.hollowengine.common.colliders.Collider
import ru.hollowhorizon.hollowengine.common.colliders.EntityCollider
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.events.factory.EventSubscription
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneChangedEvent
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.extension
import ru.hollowhorizon.hollowengine.common.scene.LocalSceneScope
import ru.hollowhorizon.hollowengine.common.scene.forEachSpatialRoot
import ru.hollowhorizon.hollowengine.common.scene.sharesSpaceWith
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.sounds.outline
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import java.util.*

internal object SceneDebugOverlays {
    private val IDENTITY: Mat4f = MutableMat4f().setIdentity()

    private const val CROSS = 0.06f
    private const val FLOOR_STEP = 0.25f
    private const val FLOOR_LINES = 6

    private val FLOOR_COLOR = 0x40FFFFFF
    private val IK_TARGET_COLOR = 0xFFB57CFF.toInt()
    private val IK_CHAIN_COLOR = 0xFF4FD1FF.toInt()
    private val IK_REACH_COLOR = 0x884FD1FF.toInt()
    private val IK_POLE_COLOR = 0x88B57CFF.toInt()
    private val SELECTED_COLOR = 0xFFFFA333.toInt()
    private val FRAME_COLOR = 0x66FFA333
    private val SOUND_AREA_COLOR = 0xFF70BCD8.toInt()
    private val DECAL_COLOR = 0xFFC77DDB.toInt()
    private val DECAL_SOURCE_COLOR = 0xFFFFE08A.toInt()
    private val DECAL_DIRECTION_COLOR = 0xFF7FD4FF.toInt()

    fun floor(lines: DebugLines.Batch) {
        val reach = FLOOR_LINES * FLOOR_STEP
        for (step in -FLOOR_LINES..FLOOR_LINES) {
            val at = step * FLOOR_STEP
            lines.line(Vec3f(at, 0f, -reach), Vec3f(at, 0f, reach), FLOOR_COLOR)
            lines.line(Vec3f(-reach, 0f, at), Vec3f(reach, 0f, at), FLOOR_COLOR)
        }
    }

    fun ikOverlay(lines: DebugLines.Batch, root: SceneObject, selected: SceneObject? = null) {
        visitActive(root) { node ->
            for ((id, component) in node.components) {
                if (component !is IkChain || !node.componentEnabled(id)) continue
                val joints = component.links(node).map { it.worldTransform.getTranslation() }
                joints.zipWithNext { start, next -> lines.line(start, next, IK_CHAIN_COLOR) }
                resolveIkNodeMatrix(component.targetAddress, node)?.getTranslation()?.let { position ->
                    lines.line(joints.last(), position, IK_REACH_COLOR)
                    cross(lines, position, if (node === selected) SELECTED_COLOR else IK_TARGET_COLOR)
                }
                if (joints.size > 2) {
                    resolveIkNodeMatrix(component.poleAddress, node)?.getTranslation()?.let { position ->
                        lines.line(joints[1], position, IK_POLE_COLOR)
                        cross(lines, position, IK_POLE_COLOR)
                    }
                }
            }
        }
    }

    fun colliders(lines: DebugLines.Batch, colliders: List<EntityCollider>, selectedId: String? = null) {
        for (collider in colliders) {
            val isSelected = selectedId != null && selectedId == collider.name
            val color = if (isSelected) SELECTED_COLOR else ColliderDebugRenderer.colorOf(collider.spec.modes)
            collider.volume.outline { start, end -> lines.line(start.toVec3f(), end.toVec3f(), color) }
            if (isSelected && collider.volume !== collider.volume.frame) {
                collider.volume.frame.outline { start, end -> lines.line(start.toVec3f(), end.toVec3f(), FRAME_COLOR) }
            }
        }
    }

    fun soundAreas(lines: DebugLines.Batch, root: SceneObject, selectedId: UUID? = null) {
        forEachEnabledAttachment<Sound>(root) { _, bindingId, spec, holder ->
            if (spec.areas.isEmpty()) return@forEachEnabledAttachment
            val color = if (selectedId == bindingId) SELECTED_COLOR else SOUND_AREA_COLOR
            for (area in spec.areas) {
                area.outline { start, end ->
                    lines.line(
                        holder.transform(start, 1f, MutableVec3f()), holder.transform(end, 1f, MutableVec3f()), color
                    )
                }
            }
        }
    }

    fun decalShapes(lines: DebugLines.Batch, root: SceneObject, selectedId: UUID? = null) {
        forEachEnabledAttachment<Decal>(root) { node, bindingId, spec, holder ->
            val placement = Matrix4f(holder.asMatrix4f())
            val extent = DecalExtents.of(node, spec, placement, DecalGround.floor())
            if (!extent.isValid) return@forEachEnabledAttachment
            val shape = Matrix4f(placement).mul(DecalShapes.unitCube(extent))
            if (selectedId != bindingId) {
                DecalShapes.edges(shape) { start, end ->
                    lines.line(
                        Vec3f(start.x, start.y, start.z), Vec3f(end.x, end.y, end.z), DECAL_COLOR
                    )
                }
            } else {
                DecalShapes.guide(shape) { start, end, part ->
                    lines.line(Vec3f(start.x, start.y, start.z), Vec3f(end.x, end.y, end.z), decalGuideColor(part))
                }
            }
        }
    }

    private class BoneColorsCache(scene: Scene) : AutoCloseable {
        var root: SceneObject? = null
        var dirty: Boolean = true
        var colors: Map<String, Int> = emptyMap()
        private val subscription: EventSubscription = scene.onChanged.register { event ->
            if (event !is SceneChangedEvent.Transform) dirty = true
        }

        override fun close() {
            subscription.close()
            root = null
            colors = emptyMap()
        }
    }

    fun boneColors(root: SceneObject): Map<String, Int> {
        val cache = root.scene.extension { BoneColorsCache(root.scene) }
        if (cache.root === root && !cache.dirty) return cache.colors

        val colors = HashMap<String, Int>()
        val activeNodes = ArrayList<SceneObject>()
        visitActive(root) { node ->
            activeNodes += node
            val name = if (node.modelSource != null) node.poseName else node.name
            for ((id, component) in node.components) {
                if (!node.componentEnabled(id)) continue
                val color = componentColor(component) ?: continue
                colors.putIfAbsent(name, color)
                break
            }
        }
        for (node in activeNodes) {
            for ((id, component) in node.components) {
                if (component is IkChain && node.componentEnabled(id)) {
                    component.links(node).forEach { link ->
                        colors[if (link.modelSource != null) link.poseName else link.name] = IK_CHAIN_COLOR
                    }
                }
            }
        }
        cache.root = root
        cache.dirty = false
        cache.colors = colors
        return colors
    }

    private fun componentColor(component: Any): Int? = when (component) {
        is IkChain -> IK_CHAIN_COLOR
        is Collider -> 0xFFE05A5A.toInt()
        is Decal -> DECAL_COLOR
        is Sound -> SOUND_AREA_COLOR
        is VfxNodeSpec -> 0xFFFF8A3D.toInt()
        is UiPanel -> 0xFF5FB3E6.toInt()
        is MeshExtrusionSpec -> 0xFF60B6C9.toInt()
        is MeshWeldSpec -> 0xFF7FD48C.toInt()
        is ItemSlot -> 0xFFE8C547.toInt()
        else -> null
    }

    private inline fun <reified T : Any> forEachEnabledAttachment(
        root: SceneObject,
        crossinline visit: (node: SceneObject, bindingId: UUID, spec: T, holder: Mat4f) -> Unit,
    ) {
        val inverseRoot = MutableMat4f()
        val hasInverse = root.childScope !is LocalSceneScope && root.worldTransform.invert(inverseRoot)
        visitActive(root) { node ->
            if (node.modelSource != null && !node.acceptsPose) return@visitActive
            var holder: Mat4f? = null
            for ((id, component) in node.components) {
                if (component !is T || !node.componentEnabled(id)) continue
                val matrix = holder ?: (if (node === root) IDENTITY
                else if (hasInverse) inverseRoot.mul(node.worldTransform, MutableMat4f())
                else node.worldTransform).also { holder = it }
                visit(node, id, component, matrix)
            }
        }
    }

    private inline fun visitActive(root: SceneObject, crossinline visit: (SceneObject) -> Unit) {
        if (root.isRemoved || !root.isActive) return
        root.forEachSpatialRoot { branch -> walkActive(branch) { visit(it) } }
    }

    private fun walkActive(node: SceneObject, visit: (SceneObject) -> Unit) {
        if (node.isRemoved || !node.isActive) return
        visit(node)
        for (child in node.physicalChildren) if (node.sharesSpaceWith(child)) walkActive(child, visit)
    }

    private fun cross(lines: DebugLines.Batch, center: Vec3f, color: Int) {
        lines.line(center - Vec3f(CROSS, 0f, 0f), center + Vec3f(CROSS, 0f, 0f), color)
        lines.line(center - Vec3f(0f, CROSS, 0f), center + Vec3f(0f, CROSS, 0f), color)
        lines.line(center - Vec3f(0f, 0f, CROSS), center + Vec3f(0f, 0f, CROSS), color)
    }

    private fun decalGuideColor(part: DecalGuidePart): Int = when (part) {
        DecalGuidePart.VOLUME -> SELECTED_COLOR
        DecalGuidePart.SOURCE -> DECAL_SOURCE_COLOR
        DecalGuidePart.DIRECTION -> DECAL_DIRECTION_COLOR
    }

    private fun Vec3.toVec3f() = Vec3f(x.toFloat(), y.toFloat(), z.toFloat())
}
