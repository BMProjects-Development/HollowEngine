package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.render.WorldSceneBinding
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.SceneRenderables
import ru.hollowhorizon.hollowengine.client.vfx.render.*
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.spatialScope
import ru.hollowhorizon.hollowengine.common.scene.extension
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import ru.hollowhorizon.hollowengine.common.utils.math.*
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.util.*
import kotlin.math.sqrt

/**
 * Coordinate-space helpers for standalone VFX behaviors operating directly on [SceneObject] transforms.
 */
internal object VfxSpace {

    fun extractScenePose(
        node: SceneObject,
        spec: VfxNodeSpec,
        matrix: MutableMat4f,
        placement: Mat4f = Mat4f.IDENTITY,
        position: MutableVec3f = MutableVec3f(),
        rotation: MutableQuatF = MutableQuatF(),
        scale: MutableVec3f = MutableVec3f(),
    ) {
        val world = if (placement === Mat4f.IDENTITY) matrix.set(node.worldTransform)
            else placement.mul(node.worldTransform, matrix)
        world.getTranslation(position)
        val sx = sqrt(world.m00 * world.m00 + world.m10 * world.m10 + world.m20 * world.m20)
        val sy = sqrt(world.m01 * world.m01 + world.m11 * world.m11 + world.m21 * world.m21)
        val sz = sqrt(world.m02 * world.m02 + world.m12 * world.m12 + world.m22 * world.m22)
        scale.set(sx, sy, sz)
        if (spec is VfxEmitterSpec && spec.space == VfxSimulationSpace.WORLD && !spec.inheritRotation) {
            rotation.set(node.localTransform.rotation)
            matrix.setIdentity().compose(position, rotation, scale)
            return
        }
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
}

/** Client runtime behavior driven by a [VfxNodeSpec] component on a [SceneObject]. */
abstract class VfxBehaviorComponent<S : VfxNodeSpec>(
    val owner: SceneObject,
    val componentId: UUID,
    val spec: S,
) : Renderable {

    val key: String = "${owner.address.keyString()}#$componentId"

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

    private fun setActivity(host: SceneVfxEffects?) {
        if (active && runtime === host) return
        if (this is VfxViewEffect<*>) {
            runtime?.viewEffects?.remove(this)
            host?.viewEffects?.add(this)
        }
        if (host != null) runtime = host
        active = host != null
    }

    private var bound = false
    private var compiledSources: List<String> = emptyList()

    internal var parentEmitter: VfxEmitter? = null
        private set

    /** Whether this component submits visual draws into [VfxRenderBucket]. */
    protected open val rendersDraws: Boolean get() = false

    val isNodeActive: Boolean
        get() {
            if (!active || owner.isRemoved || owner.scene.isClosed || !owner.isVisible || !owner.componentEnabled(
                    componentId
                )
            ) {
                return false
            }
            val parent = parentEmitter ?: return owner.isActive
            return parent.isNodeActive && isEnabledUpTo(owner, parent.owner)
        }

    override val hasDraws: Boolean get() = rendersDraws && isNodeActive

    open val isIdle: Boolean get() = true
    open val readsLight: Boolean get() = false

    open fun activate() {
        val scope = owner.spatialScope
        val host = if (scope == null) owner.scene.extension(::SceneVfxEffects)
            else scope.extensionOrNull(SceneVfxEffects::class) ?: return
        if (runtime !== host) {
            runtime?.unregister(this)
            bound = false
        }
        setActivity(host)
        host.register(this)
        if (rendersDraws) SceneRenderables.register(owner, componentId, this)
        activateBinding()
    }

    /** Suspended components can receive authored values without lifecycle callbacks. */
    private fun activateBinding() {
        if (bound) onSpecChanged(null)
        else {
            compileExpressions(spec)
            ensureBound()
        }
    }

    internal open fun onSpecChanged(paths: Set<SchemaPath>?) {
        if (!active) return
        val nextSources = spec.expressions().filter { it.isNotBlank() }.distinct()
        val expressionsChanged = nextSources != compiledSources
        if (!expressionsChanged && !requiresFullRebind(paths)) {
            onParametersChanged()
            return
        }
        compileExpressions(spec)
        bound = false
        ensureBound()
        runtime?.markTopologyDirty()
    }

    /**
     * Whether a schema edit touching [paths] (or null when refreshed from a blueprint) requires a full [onBind],
     * or can refresh samplers in-place via [onParametersChanged] without resetting runtime state.
     */
    protected open fun requiresFullRebind(paths: Set<SchemaPath>?): Boolean = false

    /** Refreshes samplers/parameters in-place when [requiresFullRebind] returns false. */
    protected open fun onParametersChanged() = onBind()

    open fun suspend() {
        setActivity(null)
        pause()
        if (rendersDraws) SceneRenderables.unregister(owner, componentId)
        runtime?.onBehaviorSuspended(this)
    }

    open fun remove() {
        setActivity(null)
        if (rendersDraws) SceneRenderables.unregister(owner, componentId)
        runtime?.unregister(this)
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
        frame.vfx().submit(this, sceneToView)
    }

    internal fun activateBlueprint(host: SceneVfxEffects, parent: VfxEmitter, childSeed: Int) {
        parentEmitter = parent
        setActivity(host)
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
        if (!active || runtime !== host) {
            setActivity(host)
            host.markTopologyDirty()
            activateBinding()
            if (host.isPaused) {
                (this as? VfxEmitter)?.hold()
                pause()
            }
        }
    }

    internal fun suspendBlueprint() {
        if (!active) return
        setActivity(null)
        runtime?.markTopologyDirty()
        pause()
    }

    internal fun removeBlueprint() {
        setActivity(null)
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
        VfxSpace.extractScenePose(owner, spec, worldMatrix, placementAxes, position, rotation, scale)
        onPlaced()
    }

    protected open val placementAxes: Mat4f get() = Mat4f.IDENTITY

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
        if (owner.scene.extensionOrNull<WorldSceneBinding>() != null) {
            val eye = placement.originAffine(Vector3f())
            host.camera.set(eye.x, eye.y, eye.z)
        } else host.setCamera(viewCamera)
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

internal object ClientVfxBridge : VfxClientBridge {
    fun install() {
        if (VfxNodeSpec.clientBridge == null) VfxNodeSpec.clientBridge = this
    }

    fun createBehavior(owner: SceneObject, id: UUID, spec: VfxNodeSpec): VfxBehaviorComponent<*>? = when (spec) {
        is VfxEmitterSpec -> VfxEmitter(owner, id, spec)
        is ParticleAppearance -> ParticleChannels(owner, id, spec)
        is VfxTrailSpec -> VfxTrailRenderer(owner, id, spec)
        is VfxBeamSpec -> VfxBeamRenderer(owner, id, spec)
        is Decal -> VfxDecalNode(owner, id, spec)
        is VfxSoundSpec -> VfxSoundNode(owner, id, spec)
        is VfxPostEffectSpec -> VfxPostEffectNode(owner, id, spec)
        is VfxCameraShakeSpec -> VfxCameraShake(owner, id, spec)
        is VfxSkySpec -> VfxSkyNode(owner, id, spec)
        else -> null
    }

    override fun onEnable(spec: VfxNodeSpec) {
        val node = spec.owner as? SceneObject ?: return
        if (node.scene.context.side != LogicalSide.CLIENT) return
        val existing = spec.clientRuntime as? VfxBehaviorComponent<*>
        val behavior =
            existing ?: createBehavior(node, spec.componentId, spec)?.also { spec.clientRuntime = it } ?: return
        behavior.activate()
    }

    override fun onChanged(spec: VfxNodeSpec, paths: Set<SchemaPath>) {
        (spec.clientRuntime as? VfxBehaviorComponent<*>)?.onSpecChanged(paths)
    }

    override fun onDisable(spec: VfxNodeSpec) {
        (spec.clientRuntime as? VfxBehaviorComponent<*>)?.suspend()
    }

    override fun onDestroy(spec: VfxNodeSpec) {
        val behavior = spec.clientRuntime as? VfxBehaviorComponent<*> ?: return
        spec.clientRuntime = null
        behavior.remove()
    }
}

internal fun SceneObject.vfxBehavior(): VfxBehaviorComponent<*>? {
    if (isRemoved) return null
    if (isTemplate) {
        var cursor = physicalParent
        while (cursor != null && cursor.isTemplate) cursor = cursor.physicalParent
        val emitterSpec = cursor?.let(VfxBranch::settings) as? VfxEmitterSpec ?: return null
        val emitter = emitterSpec.clientRuntime as? VfxEmitter ?: return null
        return emitter.findBlueprint(this)
    }
    return VfxBranch.settings(this)?.clientRuntime as? VfxBehaviorComponent<*>
}

internal fun SceneObject.vfxEmitter(): VfxEmitter? = vfxBehavior() as? VfxEmitter
