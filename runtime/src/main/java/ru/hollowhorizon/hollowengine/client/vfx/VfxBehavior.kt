package ru.hollowhorizon.hollowengine.client.vfx

import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.utils.math.conjugate
import ru.hollowhorizon.hollowengine.client.utils.math.rotateBy
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.ComponentOwner
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.*
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxProperty
import ru.hollowhorizon.hollowengine.common.vfx.keyString
import java.util.UUID
import kotlin.math.sqrt

/**
 * Computes effect-relative poses directly from [SceneObject] transforms without mirroring the scene
 * into a second node hierarchy.
 */
internal object VfxSpace {
    fun eulerOf(euler: Vec3f): QuatF = eulerRotationXyz(euler)

    fun computePose(
        branchRoot: SceneObject,
        node: SceneObject,
        matrix: MutableMat4f,
        position: MutableVec3f,
        rotation: MutableQuatF,
        scale: MutableVec3f,
        scratch: MutableList<SceneObject> = ArrayList(8),
    ) {
        if (node === branchRoot || !collectChain(branchRoot, node, scratch)) {
            matrix.setIdentity()
            position.set(Vec3f.ZERO)
            rotation.set(0f, 0f, 0f, 1f)
            scale.set(Vec3f.ONES)
            scratch.clear()
            return
        }
        matrix.setIdentity()
        rotation.set(0f, 0f, 0f, 1f)
        scale.set(Vec3f.ONES)
        for (i in scratch.lastIndex downTo 0) {
            val local = scratch[i].localTransform
            matrix.mul(local.matrixF)
            val rot = QuatF(rotation.x, rotation.y, rotation.z, rotation.w)
            rot.mul(local.rotation, rotation)
            scale.set(scale.x * local.scale.x, scale.y * local.scale.y, scale.z * local.scale.z)
        }
        position.set(matrix.m03, matrix.m13, matrix.m23)
        scratch.clear()
    }

    fun branchPosition(branchRoot: SceneObject, node: SceneObject, into: MutableVec3f = MutableVec3f()): MutableVec3f {
        if (branchRoot.parent == null) {
            return into.set(node.worldTransform.getTranslation())
        }
        val invRoot = MutableMat4f()
        return if (branchRoot.worldTransform.invert(invRoot)) {
            val relative = MutableMat4f()
            invRoot.mul(node.worldTransform, relative)
            into.set(relative.m03, relative.m13, relative.m23)
        } else {
            into.set(node.worldTransform.getTranslation())
        }
    }

    fun transformPoint(matrix: Mat4f, point: Vec3f, into: MutableVec3f = MutableVec3f()): MutableVec3f =
        matrix.transform(point, 1f, into)

    fun transformDirection(matrix: Mat4f, direction: Vec3f, into: MutableVec3f = MutableVec3f()): MutableVec3f =
        matrix.transform(direction, 0f, into)

    fun toFollowedMatrix(
        position: Vec3f,
        rotation: QuatF,
        scale: Vec3f,
        into: MutableMat4f,
        inheritRotation: Boolean,
        inheritScale: Boolean,
    ): MutableMat4f {
        into.setIdentity().translate(position)
        if (inheritRotation) into.rotate(rotation)
        if (inheritScale) into.scale(scale)
        return into
    }

    fun toLocalPoint(branchRoot: SceneObject, parentNode: SceneObject?, world: Vec3f): Vec3f {
        if (parentNode == null || parentNode === branchRoot) return Vec3f(world)
        val matrix = MutableMat4f()
        val pos = MutableVec3f()
        val rot = MutableQuatF()
        val scl = MutableVec3f(Vec3f.ONES)
        computePose(branchRoot, parentNode, matrix, pos, rot, scl)
        val relative = Vec3f(world.x - pos.x, world.y - pos.y, world.z - pos.z).rotateBy(rot.conjugate())
        return Vec3f(relative.x / safe(scl.x), relative.y / safe(scl.y), relative.z / safe(scl.z))
    }

    private fun safe(value: Float): Float = if (value in -1.0e-6f..1.0e-6f) 1f else value

    private fun collectChain(branchRoot: SceneObject, node: SceneObject, into: MutableList<SceneObject>): Boolean {
        into.clear()
        var current: SceneObject? = node
        while (current != null && current !== branchRoot) {
            into.add(current)
            current = current.parent
        }
        return current === branchRoot
    }
}

/**
 * Base runtime [ComponentLifecycle] for any [VfxNodeSpec] attached directly to a [SceneObject].
 *
 * Lives on the scene node itself instead of a mirrored runtime hierarchy; drives timeline values
 * directly and reads hierarchy, transforms, and enabled state from [owner].
 */
abstract class VfxBehaviorComponent<S : VfxNodeSpec>(
    val owner: SceneObject,
    val componentId: UUID,
    initialSpec: S,
) : ComponentLifecycle {
    var spec: S = initialSpec
        protected set

    val key: String = owner.address.keyString()

    var effect: VfxEffect? = null
        private set

    var expressions: VfxExpressions = VfxExpressions.EMPTY
        private set

    var seed: Int = 0
        private set

    val context = VfxEvalContext()
    val worldMatrix = MutableMat4f().setIdentity()
    val position = MutableVec3f()
    val rotation = MutableQuatF()
    val scale = MutableVec3f(Vec3f.ONES)

    private val drives = HashMap<VfxProperty, VfxDrive>()
    private val scratchPath = ArrayList<SceneObject>(8)
    private var needsRebind = true

    val isNodeActive: Boolean get() = effect?.isBehaviorActive(this) == true

    open val isIdle: Boolean get() = true
    open val readsLight: Boolean get() = false

    fun drive(property: VfxProperty): VfxDrive = drives.getOrPut(property) { VfxDrive(MAX_DRIVE_CHANNELS) }

    fun driveOrNull(property: VfxProperty): VfxDrive? = drives[property]

    internal fun ensureDrive(property: VfxProperty, channels: Int): VfxDrive =
        drives.getOrPut(property) { VfxDrive(channels) }

    internal fun clearDriveFlags() {
        drives.values.forEach { it.active.fill(false) }
    }

    override fun attach(owner: ComponentOwner, id: UUID) {
        (owner as? SceneObject)?.enclosingVfxEffect()?.invalidateBranch()
    }

    @Suppress("UNCHECKED_CAST")
    override fun change(value: Any) {
        val next = value as? S ?: return
        if (next == spec) return
        spec = next
        needsRebind = true
        (effect ?: owner.enclosingVfxEffect())?.invalidateBranch()
    }

    override fun remove() {
        close()
        val host = effect ?: if (!owner.isRemoved) owner.enclosingVfxEffect() else null
        effect = null
        host?.invalidateBranch()
    }

    internal fun syncEffect(ownerEffect: VfxEffect, nextExpressions: VfxExpressions, nextSeed: Int) {
        val changed = needsRebind || effect !== ownerEffect || expressions !== nextExpressions || seed != nextSeed
        effect = ownerEffect
        expressions = nextExpressions
        seed = nextSeed
        if (changed) {
            needsRebind = false
            onBind()
        }
    }

    internal fun markNeedsRebind() {
        needsRebind = true
    }

    fun place() {
        val branchRoot = effect?.owner ?: return
        VfxSpace.computePose(branchRoot, owner, worldMatrix, position, rotation, scale, scratchPath)
        onPlaced()
    }

    fun fillContext(effect: VfxEffect) {
        val cam = effect.camera
        val dx = position.x - cam.x
        val dy = position.y - cam.y
        val dz = position.z - cam.z
        val duration = effect.timelineSpec.duration.coerceAtLeast(MIN_DURATION)
        val local = effect.timelineTime

        context.age = local
        context.lifetime = duration
        context.progress = (local / duration).coerceIn(0f, 1f)
        context.emitterAge = effect.time
        context.effectTime = effect.time
        context.partialTick = effect.partialTick
        context.gameTime = effect.gameTime
        context.data = effect.data
        context.cameraDistance = sqrt(dx * dx + dy * dy + dz * dz)
    }

    fun transformPoint(point: Vec3f, into: MutableVec3f = MutableVec3f()): MutableVec3f =
        VfxSpace.transformPoint(worldMatrix, point, into)

    fun transformDirection(direction: Vec3f, into: MutableVec3f = MutableVec3f()): MutableVec3f =
        VfxSpace.transformDirection(worldMatrix, direction, into)

    protected open fun onBind() = Unit
    protected open fun onPlaced() = Unit
    open fun update(dt: Float) = Unit
    open fun restart() = Unit
    open fun stop(immediate: Boolean) = Unit
    open fun pause() = Unit
    open fun close() = Unit
    open fun collect(into: VfxDrawList, placement: Matrix4f) = Unit
    open fun frame() = Unit

    private companion object {
        const val MIN_DURATION = 0.01f
        const val MAX_DRIVE_CHANNELS = 4
    }
}

internal fun SceneObject.vfxBehavior(): VfxBehaviorComponent<*>? {
    if (isRemoved) return null
    val binding = VfxBranch.settingsBinding(this) ?: return null
    return componentLifecycle(binding) as? VfxBehaviorComponent<*>
}

internal fun SceneObject.vfxEmitter(): VfxEmitter? = vfxBehavior() as? VfxEmitter

internal fun SceneObject.vfxEffect(): VfxEffect? {
    if (isRemoved) return null
    val binding = VfxBranch.clockBinding(this)?.first ?: return null
    return componentLifecycle(binding) as? VfxEffect
}

internal fun SceneObject.enclosingVfxEffect(): VfxEffect? {
    var current: SceneObject? = this
    while (current != null && !current.isRemoved) {
        current.vfxEffect()?.let { return it }
        current = current.parent
    }
    return null
}
