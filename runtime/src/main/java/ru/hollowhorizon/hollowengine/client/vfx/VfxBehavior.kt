package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.SceneRenderables
import ru.hollowhorizon.hollowengine.client.utils.math.conjugate
import ru.hollowhorizon.hollowengine.client.utils.math.rotateBy
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.extension
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import ru.hollowhorizon.hollowengine.common.utils.math.*
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import ru.hollowhorizon.hollowengine.common.vfx.keyString
import java.util.UUID
import kotlin.math.sqrt

/**
 * Coordinate-space helpers for standalone VFX behaviors operating directly on [SceneObject] transforms.
 */
internal object VfxSpace {
    fun eulerOf(euler: Vec3f): QuatF = eulerRotationXyz(euler)

    fun extractScenePose(
        node: SceneObject,
        matrix: MutableMat4f,
        position: MutableVec3f,
        rotation: MutableQuatF,
        scale: MutableVec3f,
    ) {
        val world = node.worldTransform
        matrix.set(world)
        world.getTranslation(position)
        val sx = sqrt(world.m00 * world.m00 + world.m10 * world.m10 + world.m20 * world.m20)
        val sy = sqrt(world.m01 * world.m01 + world.m11 * world.m11 + world.m21 * world.m21)
        val sz = sqrt(world.m02 * world.m02 + world.m12 * world.m12 + world.m22 * world.m22)
        scale.set(sx, sy, sz)
        val rotMatrix = MutableMat3f(
            if (sx > 1e-6f) world.m00 / sx else 1f,
            if (sy > 1e-6f) world.m01 / sy else 0f,
            if (sz > 1e-6f) world.m02 / sz else 0f,
            if (sx > 1e-6f) world.m10 / sx else 0f,
            if (sy > 1e-6f) world.m11 / sy else 1f,
            if (sz > 1e-6f) world.m12 / sz else 0f,
            if (sx > 1e-6f) world.m20 / sx else 0f,
            if (sy > 1e-6f) world.m21 / sy else 0f,
            if (sz > 1e-6f) world.m22 / sz else 1f,
        )
        rotMatrix.getRotation(rotation)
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

    fun toLocalPoint(parentNode: SceneObject?, world: Vec3f): Vec3f {
        if (parentNode == null) return Vec3f(world)
        val matrix = MutableMat4f()
        val pos = MutableVec3f()
        val rot = MutableQuatF()
        val scl = MutableVec3f(Vec3f.ONES)
        extractScenePose(parentNode, matrix, pos, rot, scl)
        val relative = Vec3f(world.x - pos.x, world.y - pos.y, world.z - pos.z).rotateBy(rot.conjugate())
        return Vec3f(relative.x / safe(scl.x), relative.y / safe(scl.y), relative.z / safe(scl.z))
    }

    private fun safe(value: Float): Float = if (value in -1.0e-6f..1.0e-6f) 1f else value
}

/**
 * Standalone runtime [ComponentLifecycle] for any [VfxNodeSpec] attached directly to any [SceneObject]
 * (plain prefab node, model bone, or world VFX playback scene) — no controller component required.
 */
abstract class VfxBehaviorComponent<S : VfxNodeSpec>(
    val owner: SceneObject,
    val componentId: UUID,
    initialSpec: S,
) : ComponentLifecycle, Renderable {
    var spec: S = initialSpec
        protected set

    val key: String = owner.address.keyString()

    var runtime: SceneVfxEffects? = null
        internal set

    var expressions: VfxExpressions = VfxExpressions.EMPTY
        private set

    var seed: Int = 0
        internal set

    val context = VfxEvalContext()
    val worldMatrix = MutableMat4f().setIdentity()
    val position = MutableVec3f()
    val rotation = MutableQuatF()
    val scale = MutableVec3f(Vec3f.ONES)

    protected var active: Boolean = false
        private set
    private var bound = false
    private var compiledSources: List<String> = emptyList()
    private val framePlacement = Matrix4f()

    internal var parentEmitter: VfxEmitter? = null
        private set

    /** Whether this component submits visual draws into [VfxRenderBucket]. */
    protected open val rendersDraws: Boolean get() = false

    val isNodeActive: Boolean
        get() {
            if (!active || owner.isRemoved || owner.scene.isClosed || !owner.isVisible || !owner.componentEnabled(componentId)) {
                return false
            }
            val parent = parentEmitter ?: return owner.isActive
            return parent.isNodeActive && isEnabledUpTo(owner, parent.owner)
        }

    override val hasDraws: Boolean get() = rendersDraws && isNodeActive

    open val isIdle: Boolean get() = true
    open val readsLight: Boolean get() = false

    override fun activate() {
        active = true
        val host = owner.scene.extension(::SceneVfxEffects)
        runtime = host
        compileExpressions(spec)
        host.register(this)
        if (rendersDraws) SceneRenderables.register(owner, componentId, this)
        ensureBound()
    }

    @Suppress("UNCHECKED_CAST")
    override fun change(value: Any) {
        val next = value as? S ?: return
        if (next == spec) return
        val previous = spec
        spec = next
        if (!active) return
        if (!requiresFullRebind(previous, next)) {
            onParametersChanged(previous, next)
            return
        }
        compileExpressions(next)
        bound = false
        ensureBound()
        runtime?.markTopologyDirty()
    }

    /**
     * Whether transitioning from [previous] to [next] requires a full [onBind],
     * or can refresh samplers in-place via [onParametersChanged] without resetting runtime state.
     */
    protected open fun requiresFullRebind(previous: S, next: S): Boolean =
        previous.expressions() != next.expressions()

    /** Refreshes samplers/parameters in-place when [requiresFullRebind] returns false. */
    protected open fun onParametersChanged(previous: S, next: S) = onBind()

    override fun suspend() {
        active = false
        pause()
        if (rendersDraws) SceneRenderables.unregister(owner, componentId)
        owner.scene.extensionOrNull<SceneVfxEffects>()?.onBehaviorSuspended(this)
    }

    override fun remove() {
        active = false
        if (rendersDraws) SceneRenderables.unregister(owner, componentId)
        owner.scene.extensionOrNull<SceneVfxEffects>()?.unregister(this)
        close()
        runtime = null
        bound = false
    }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        submitToBucket(frame, sceneToView)
    }

    internal fun submitToBucket(frame: RenderFrame, sceneToView: Matrix4fc) {
        if (!hasDraws) return
        ensureBound()
        val host = runtime ?: return
        if (host.isPaused && parentEmitter == null && this !is VfxEmitter) return
        framePlacement.set(sceneToView)
        val bucketPlacement = frame.vfx().submit(frame, this, framePlacement)
        if (bucketPlacement !== framePlacement) bucketPlacement.set(framePlacement)
    }

    internal fun activateBlueprint(host: SceneVfxEffects, parent: VfxEmitter, childSeed: Int) {
        parentEmitter = parent
        active = true
        runtime = host
        seed = childSeed
        compileExpressions(spec)
        ensureBound()
        if (host.isPaused) {
            (this as? VfxEmitter)?.hold()
            pause()
        }
    }

    internal fun resumeBlueprint(host: SceneVfxEffects, parent: VfxEmitter) {
        parentEmitter = parent
        runtime = host
        if (!active) {
            active = true
            compileExpressions(spec)
            ensureBound()
            if (host.isPaused) {
                (this as? VfxEmitter)?.hold()
                pause()
            }
        }
    }

    internal fun suspendBlueprint() {
        if (!active) return
        active = false
        pause()
    }

    internal fun removeBlueprint() {
        active = false
        close()
        runtime = null
        parentEmitter = null
        bound = false
    }

    internal fun ensureBound() {
        if (bound || !active || owner.isRemoved || owner.scene.isClosed) return
        bound = true
        onBind()
        place()
    }

    internal open fun rebindWithSeed(nextSeed: Int) {
        if (seed == nextSeed && bound) return
        seed = nextSeed
        bound = false
        ensureBound()
    }

    internal fun invalidateBinding() {
        bound = false
    }

    private fun compileExpressions(current: S) {
        val sources = current.expressions().filter { it.isNotBlank() }.distinct()
        if (sources != compiledSources || (expressions === VfxExpressions.EMPTY && sources.isNotEmpty())) {
            expressions = VfxExpressions.compile(sources, runtime?.asset ?: owner.name)
            compiledSources = sources
        }
    }

    fun place() {
        if (owner.isRemoved || owner.scene.isClosed) return
        VfxSpace.extractScenePose(owner, worldMatrix, position, rotation, scale)
        onPlaced()
    }

    fun fillContext(host: SceneVfxEffects) {
        val cam = host.camera
        val dx = position.x - cam.x
        val dy = position.y - cam.y
        val dz = position.z - cam.z

        context.age = host.time
        context.lifetime = 1f
        context.progress = 0f
        context.emitterAge = host.time
        context.effectTime = host.time
        context.partialTick = host.partialTick
        context.gameTime = host.gameTime
        context.data = host.data
        context.cameraDistance = sqrt(dx * dx + dy * dy + dz * dz)
    }

    internal fun collectInWorld(into: VfxDrawList, placement: Matrix4f, viewCamera: Vec3) {
        val host = runtime ?: return
        val x = host.camera.x
        val y = host.camera.y
        val z = host.camera.z
        host.setCamera(viewCamera)
        fillContext(host)
        try {
            if (!host.isPaused || parentEmitter != null || this is VfxEmitter) {
                collect(into, placement)
            }
        } finally {
            host.camera.set(x, y, z)
            fillContext(host)
        }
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
}

internal fun isEnabledUpTo(node: SceneObject, ancestor: SceneObject): Boolean {
    var cursor: SceneObject? = node
    while (cursor != null) {
        if (cursor.isRemoved || !cursor.enabled) return false
        if (cursor === ancestor) return true
        cursor = cursor.physicalParent
    }
    return false
}

internal fun SceneObject.vfxBehavior(): VfxBehaviorComponent<*>? {
    if (isRemoved) return null
    if (isTemplate) {
        var cursor = physicalParent
        while (cursor != null && cursor.isTemplate) cursor = cursor.physicalParent
        val binding = cursor?.let(VfxBranch::settingsBinding) ?: return null
        val emitter = cursor.componentLifecycle(binding) as? VfxEmitter ?: return null
        return emitter.findBlueprint(this)
    }
    val binding = VfxBranch.settingsBinding(this) ?: return null
    return componentLifecycle(binding) as? VfxBehaviorComponent<*>
}

internal fun SceneObject.vfxEmitter(): VfxEmitter? = vfxBehavior() as? VfxEmitter
