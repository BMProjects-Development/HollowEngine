package ru.hollowhorizon.hollowengine.client.render.lighting.shadow.casters

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.VertexSorting
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.SectionPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MODEL_QUEUE
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.ModelDrawQueue
import ru.hollowhorizon.hollowengine.client.render.RenderView
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.render.entity.EmptyEntityRenderer
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLightFrame
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowFace
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowGeometry
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowWindow
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderBackend
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderVariants
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr.LOCAL_SHADOW
import ru.hollowhorizon.hollowengine.client.render.shouldHideVanillaModel

/** One camera owns the CPU scene index and replays its prepared meshes in every light. */
internal object ShadowCasters {
    private val entities = EntityShadowGeometry()
    private val columns = Long2ObjectOpenHashMap<List<EntityCaster>>()
    private var meshes: ShadowMeshes? = null
    private val queue = ModelDrawQueue(localShadow = true)
    private var state: ShadowDrawState? = null

    internal fun beforeDraw(models: Boolean) {
        val saved = state ?: ShadowDrawState().also { state = it }
        if (models) saved.prepareMeshes()
    }

    fun collect(level: ClientLevel, origin: Vec3, range: Float, partialTick: Float, coverage: ShadowWindow): ShadowBatch {
        val frame = checkNotNull(WorldViews.current.sceneLights)
        val batch = ShadowBatch(frame, entities, queue, partialTick)
        if (ShaderVariants[ShaderBackend.VANILLA, LOCAL_SHADOW] == null) return batch
        val index = meshes ?: ShadowMeshes(level, frame.eye, partialTick).also { meshes = it }
        index.collect(origin, range, batch.meshes)
        if (coverage != ShadowWindow.EMPTY) batch.collectEntities(level, origin, range, coverage, columns)
        return batch
    }

    fun endView() {
        state?.restore()
        state = null
        queue.clear()
        entities.endView()
        columns.clear()
        meshes?.clear()
        meshes = null
    }

    fun release() {
        endView()
        entities.close()
    }
}

/** Candidate selection is per light. Each face only tests the short list against its own frustum. */
internal class ShadowBatch(
    private val camera: SceneLightFrame, private val geometry: EntityShadowGeometry,
    private val queue: ModelDrawQueue, private val tick: Float,
) {
    internal val meshes = ArrayList<ShadowMesh>()
    private val entities = ArrayList<EntityCaster>()
    private val visibleEntities = ArrayList<EntityCaster>()
    private val projection = Matrix4f()
    private val view = RenderView(camera.viewMatrix, projection, isShadow = true).with(MODEL_QUEUE, queue)
    private val inverseView = Matrix4f(camera.viewMatrix).invert()

    internal fun collectEntities(
        level: ClientLevel, origin: Vec3, range: Float, window: ShadowWindow, columns: Long2ObjectOpenHashMap<List<EntityCaster>>,
    ) {
        val visibility = WorldViews.current.visibility
        val radius = range.toDouble()
        val radiusSquared = radius * radius
        if (visibility.showsEntities) {
            val renderer = Minecraft.getInstance().entityRenderDispatcher
            val area = AABB(origin, origin).inflate(radius).intersect(AABB(
                SectionPos.of(window.minX, window.minY, window.minZ).origin().let(Vec3::atLowerCornerOf),
                SectionPos.of(window.maxX, window.maxY, window.maxZ).origin().let(Vec3::atLowerCornerOf),
            ))
            for (entity in level.getEntities(null as Entity?, area)) {
                if (!entity.isAlive || entity.isSpectator || !visibility.shows(entity)) continue
                if (renderer.getRenderer(entity) is EmptyEntityRenderer || entity.shouldHideVanillaModel()) continue
                val point = entity.getPosition(tick)
                val box = entity.boundingBoxForCulling.move(point.subtract(entity.position()))
                if (box.distanceToSqr(origin) < radiusSquared) entities.add(EntityCaster(entity, point, box))
            }
        }
        if (!visibility.world) return
        ShadowGeometry.columns(origin, range, window) { x, z, _, _, _, _ ->
            val key = ChunkPos.asLong(x, z)
            val blocks = columns[key] ?: blockCasters(level, x, z).also { columns.put(key, it) }
            for (block in blocks) if (block.bounds.distanceToSqr(origin) < radiusSquared) entities.add(block)
        }
    }

    private fun blockCasters(level: ClientLevel, x: Int, z: Int): List<EntityCaster> {
        val chunk = level.chunkSource.getChunk(x, z, false) ?: return emptyList()
        if (chunk.blockEntities.isEmpty()) return emptyList()
        val dispatcher = Minecraft.getInstance().blockEntityRenderDispatcher
        return buildList {
            for ((pos, entity) in chunk.blockEntities) {
                if (entity.isRemoved || !entity.type.isValid(entity.blockState) || dispatcher.getRenderer(entity) == null) continue
                add(EntityCaster(entity, Vec3.atLowerCornerOf(pos), AABB(pos)))
            }
        }
    }

    /** Stage the actual draws before allocating or restoring a working tile. Consume with [draw] if true. */
    fun prepare(face: ShadowFace): Boolean {
        visibleEntities.clear()
        for (entity in entities) if (face.frustum.isVisible(entity.bounds)) visibleEntities.add(entity)
        if (meshes.isEmpty() && visibleEntities.isEmpty()) return false
        val eye = camera.eye
        projection.set(face.matrix)
            .translate((eye.x() - face.origin.x).toFloat(), (eye.y() - face.origin.y).toFloat(), (eye.z() - face.origin.z).toFloat())
            .mul(inverseView)
        if (meshes.isNotEmpty()) withMatrices {
            for (mesh in meshes) {
                if (mesh.bounds != null && !face.frustum.isVisible(mesh.bounds)) continue
                ShadowCasters.beforeDraw(models = true)
                mesh.submit(eye, tick, view)
            }
        }
        return visibleEntities.isNotEmpty() || queue.hasDraws
    }

    fun draw(face: ShadowFace) = withMatrices {
        ShadowCasters.beforeDraw(models = queue.hasDraws)
        geometry.draw(visibleEntities, camera.eye, tick, face::bind)
        if (queue.hasDraws) {
            face.bind()
            queue.flush()
        }
    }

    private inline fun withMatrices(body: () -> Unit) {
        val previousProjection = RenderSystem.getProjectionMatrix()
        val sorting = RenderSystem.getVertexSorting()
        val stack = RenderSystem.getModelViewStack()
        stack.pushMatrix().set(camera.viewMatrix)
        try {
            RenderSystem.applyModelViewMatrix()
            RenderSystem.setProjectionMatrix(projection, VertexSorting.DISTANCE_TO_ORIGIN)
            body()
        } finally {
            stack.popMatrix()
            RenderSystem.applyModelViewMatrix()
            RenderSystem.setProjectionMatrix(previousProjection, sorting)
        }
    }
}
