package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.scene.ScenePosePhaser
import ru.hollowhorizon.hollowengine.client.scene.ScenePoseRequest
import ru.hollowhorizon.hollowengine.client.scene.poseDriver
import ru.hollowhorizon.hollowengine.client.scene.poseDriverOrNull
import ru.hollowhorizon.hollowengine.client.scene.sceneAnimators
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.common.data.NbtDataStore
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneConstraintSolver
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import ru.hollowhorizon.hollowengine.common.scene.extension
import ru.hollowhorizon.hollowengine.common.vfx.VfxPlayPacket

/**
 * A standalone playing effect scene (any `.prefab` or legacy `.vfx` with emitters / animators)
 * and whatever world position or entity it follows.
 */
class VfxPlayback(
    val handle: Int,
    scene: Scene,
    root: SceneObject,
    private val entity: Entity?,
    val asset: String = "",
    val assetId: ResourceLocation? = null,
) {
    private val data = NbtDataStore()
    private var hasData = false
    private var lastX = Double.NaN
    private var lastY = Double.NaN
    private var lastZ = Double.NaN

    var scene: Scene = scene
        private set
    var root: SceneObject = root
        private set

    val runtime: SceneVfxEffects
        get() = scene.extension(::SceneVfxEffects)

    var position: Vec3 = Vec3.ZERO
        private set

    val isFinished: Boolean
        get() {
            if (entity != null && !entity.isAlive) return true
            val animators = scene.sceneAnimators?.active.orEmpty()
            val animatorsActive = animators.any { animator ->
                val target = animator.resolveTargetNode() ?: return@any false
                val driver = target.poseDriverOrNull() ?: return@any true
                !driver.pipeline.isEmpty
            }
            if (runtime.isStopping) return runtime.isFinished
            return runtime.isFinished && !animatorsActive
        }

    fun moveTo(next: Vec3) {
        position = next
    }

    fun applyData(tag: CompoundTag) {
        hasData = true
        data.load(tag)
        runtime.readData(data)
    }

    internal fun reload(environment: VfxEnvironment): Boolean {
        if (asset.isBlank()) return false
        val (nextScene, nextRoot) = VfxAssets.instantiateScene(asset, environment) ?: return false
        val nextRuntime = nextScene.extension(::SceneVfxEffects)
        nextRuntime.moveTo(position, resetAnchor = true)
        if (hasData) nextRuntime.readData(data)
        close()
        scene = nextScene
        root = nextRoot
        return true
    }

    fun stop(immediate: Boolean) = runtime.stop(immediate)

    fun close() {
        if (!scene.isClosed) scene.close()
    }

    fun update(dt: Float, partialTick: Float, gameTime: Float, camera: Vec3) {
        val next = entity?.getPosition(partialTick)?.add(0.0, entity.bbHeight * 0.5, 0.0) ?: position
        val host = runtime
        if (dt > 0f && !lastX.isNaN()) {
            host.setVelocity(
                ((next.x - lastX) / dt).toFloat(),
                ((next.y - lastY) / dt).toFloat(),
                ((next.z - lastZ) / dt).toFloat(),
            )
        }
        lastX = next.x
        lastY = next.y
        lastZ = next.z

        position = next
        val frame = TickHandler.renderFrame
        val animators = scene.sceneAnimators?.active?.toList().orEmpty()
        if (animators.isNotEmpty()) {
            val requests = animators.mapNotNull { animator ->
                val target = animator.preparePipeline() ?: return@mapNotNull null
                val context = AnimatorEvaluationContext().also {
                    it.time = gameTime
                    it.partialTick = partialTick
                    it.gameTime = gameTime / 20f
                }
                ScenePoseRequest(root = target, driver = target.poseDriver(), context = context)
            }
            ScenePosePhaser.poseScene(root, requests, frame, evaluatePlainSceneWhenEmpty = false)
        } else if (SceneConstraintSolver.needsEvaluation(root)) {
            ScenePosePhaser.poseScene(root, emptyList(), frame)
        }
        host.moveTo(next)
        host.setCamera(camera)
        host.partialTick = partialTick
        host.gameTime = gameTime
        host.update(dt)
        host.updateFrame()
    }

    internal fun collectInWorld(frame: VfxDrawList, placement: Matrix4f, viewCamera: Vec3) {
        runtime.collectInWorld(frame, placement, viewCamera)
    }
}

/**
 * The effects playing in one level.
 */
class VfxScene(private val environment: VfxEnvironment) {
    private val playbacks = ArrayList<VfxPlayback>()
    private var lastGameTime = Float.NaN

    val isEmpty: Boolean get() = playbacks.isEmpty()

    fun play(handle: Int, asset: String, position: Vec3, entity: Entity?, data: CompoundTag): VfxPlayback? {
        val (scene, root) = VfxAssets.instantiateScene(asset, environment) ?: return null
        scene.extension(::SceneVfxEffects).moveTo(position, resetAnchor = true)

        val playback = VfxPlayback(handle, scene, root, entity, asset, VfxAssets.resolveId(asset))
        playback.moveTo(position)
        if (!data.isEmpty) playback.applyData(data)

        val iter = playbacks.iterator()
        while (iter.hasNext()) {
            val existing = iter.next()
            if (existing.handle == handle) {
                existing.close()
                iter.remove()
            }
        }
        playbacks += playback
        return playback
    }

    fun of(handle: Int): VfxPlayback? = playbacks.firstOrNull { it.handle == handle }

    fun reloadEffect(id: ResourceLocation) {
        val iter = playbacks.iterator()
        while (iter.hasNext()) {
            val playback = iter.next()
            val assetId = playback.assetId ?: continue
            val matches = assetId == id || ScenePrefabs.evaluate(
                assetId,
                side = LogicalSide.CLIENT
            )?.dependencies?.contains(id) == true
            if (!matches) continue
            if (!playback.reload(environment)) {
                playback.close()
                iter.remove()
            }
        }
    }

    fun clear() {
        playbacks.forEach(VfxPlayback::close)
        playbacks.clear()
    }

    fun update(camera: Vec3) {
        val now = TickHandler.gameTime
        val dt = when {
            lastGameTime.isNaN() -> 0f
            else -> ((now - lastGameTime) / TICKS_PER_SECOND).coerceIn(0f, MAX_STEP_SECONDS)
        }
        lastGameTime = now

        val budget = VfxBudget.share(playbacks.size)
        val partialTick = TickHandler.partialTick
        playbacks.forEach { playback ->
            playback.runtime.budget = budget
            playback.update(dt, partialTick, now, camera)
        }
        val iter = playbacks.iterator()
        while (iter.hasNext()) {
            val playback = iter.next()
            if (playback.isFinished) {
                playback.close()
                iter.remove()
            }
        }
    }

    fun forEachPlayback(action: (VfxPlayback) -> Unit) {
        playbacks.forEach(action)
    }

    private companion object {
        const val TICKS_PER_SECOND = 20f
        const val MAX_STEP_SECONDS = 0.25f
    }
}

/**
 * How many particles all the effects on screen may have between them.
 */
object VfxBudget {
    var limit: Int = 8000

    fun share(consumers: Int): Int = if (consumers <= 0) limit else (limit / consumers).coerceAtLeast(16)
}

/**
 * The effects of the client, one scene per level.
 */
object VfxScenes {
    private var level: ClientLevel? = null
    private var scene: VfxScene? = null

    fun current(): VfxScene? {
        val current = Minecraft.getInstance().level ?: return null
        if (level !== current) {
            scene?.clear()
            level = current
            scene = VfxScene(VfxWorldEnvironment(current))
        }
        return scene
    }

    fun play(packet: VfxPlayPacket) {
        val scene = current() ?: return
        val position = packet.position ?: packet.entity?.let { Vec3(it.x, it.y, it.z) } ?: Vec3.ZERO
        scene.play(packet.handle, packet.effect, position, packet.entity, packet.data)
    }

    fun stop(handle: Int, immediate: Boolean) {
        scene?.of(handle)?.stop(immediate)
    }

    fun move(handle: Int, position: Vec3) {
        scene?.of(handle)?.moveTo(position)
    }

    fun applyData(handle: Int, data: CompoundTag) {
        scene?.of(handle)?.applyData(data)
    }

    fun onAssetsReloaded() {
        scene?.clear()
    }

    fun onEffectReloaded(id: ResourceLocation) {
        scene?.reloadEffect(id)
    }
}
