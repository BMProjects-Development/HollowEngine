package ru.hollowhorizon.hollowengine.client.render.lighting.shadow.casters

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.*
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LightTexture
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Vector3dc
import org.lwjgl.opengl.GL33.GL_TEXTURE0
import ru.hollowhorizon.hollowengine.client.models.internal.drawWithShader
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.LocalShadowBackend
import ru.hollowhorizon.hollowengine.client.render.FrameStorage
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper
import java.util.IdentityHashMap

/** Build the camera-relative vertices at most once per caster and view, even across many lights. */
internal class EntityShadowGeometry : MultiBufferSource, AutoCloseable {
    private class Mesh(val texture: ResourceLocation, val buffer: VertexBuffer)
    private class Layer(val texture: ResourceLocation, val vertices: BufferBuilder)
    private val byCaster = IdentityHashMap<Any, List<Mesh>>()
    private val layers = linkedMapOf<RenderType, Layer>()
    private val staging = ArrayList<ByteBufferBuilder>()
    private val buffers = ArrayList<VertexBuffer>()
    private val storage = FrameStorage.Entry(::dispose)
    private var used = 0

    private val layout = VertexFormat.builder()
        .add("Position", VertexFormatElement.POSITION)
        .add("Color", VertexFormatElement.COLOR)
        .add("UV0", VertexFormatElement.UV0)
        .build()

    override fun getBuffer(type: RenderType): VertexConsumer {
        val layer = if (IrisHelper.hasIris) IrisHelper.unwrap(type) else type
        if (layer !is RenderType.CompositeRenderType || layer.isOutline) return DiscardVertices
        val mode = layer.mode()
        if (mode != VertexFormat.Mode.QUADS && mode != VertexFormat.Mode.TRIANGLES) return DiscardVertices
        val format = layer.format()
        if (!format.contains(VertexFormatElement.NORMAL) || !format.contains(VertexFormatElement.COLOR) ||
            !format.contains(VertexFormatElement.UV0)) return DiscardVertices
        return layers.getOrPut(layer) {
            val texture = layer.state().textureState.cutoutTexture().orElse(null) ?: return DiscardVertices
            if (layers.size == staging.size) staging += ByteBufferBuilder(RenderType.SMALL_BUFFER_SIZE)
            Layer(texture, BufferBuilder(staging[layers.size], mode, layout))
        }.vertices
    }

    private fun capture(caster: EntityCaster, eye: Vector3dc, tick: Float): List<Mesh> {
        val mc = Minecraft.getInstance()
        val pose = PoseStack()
        val point = caster.position
        pose.translate(point.x - eye.x(), point.y - eye.y(), point.z - eye.z())
        try {
            when (val owner = caster.owner) {
                is Entity -> {
                    val renderer = mc.entityRenderDispatcher.getRenderer(owner)
                    val offset = renderer.getRenderOffset(owner, tick)
                    pose.translate(offset.x, offset.y, offset.z)
                    renderer.render(owner, owner.getViewYRot(tick), tick, pose, this, LightTexture.FULL_BRIGHT)
                }
                is BlockEntity -> mc.blockEntityRenderDispatcher.getRenderer(owner)?.render(
                    owner, tick, pose, this, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY,
                )
            }
            return layers.values.mapNotNull { layer ->
                val data = layer.vertices.build() ?: return@mapNotNull null
                if (buffers.size == used) buffers += VertexBuffer(VertexBuffer.Usage.DYNAMIC)
                val buffer = buffers[used++]
                buffer.bind()
                buffer.upload(data)
                Mesh(layer.texture, buffer)
            }
        } catch (failure: Throwable) {
            staging.forEach(ByteBufferBuilder::close)
            staging.clear()
            throw failure
        } finally {
            layers.clear()
        }
    }

    fun draw(casters: List<EntityCaster>, eye: Vector3dc, tick: Float, rebind: () -> Unit) {
        if (casters.isEmpty()) return
        storage.touch()
        for (caster in casters) byCaster.getOrPut(caster.owner) { capture(caster, eye, tick) }
        rebind()
        RenderSystem.disableCull()
        drawWithShader(LocalShadowBackend.fallbackShader(false)) {
            RenderSystem.activeTexture(GL_TEXTURE0)
            for (caster in casters) for (mesh in byCaster.getValue(caster.owner)) {
                RenderSystem.bindTexture(Minecraft.getInstance().textureManager.getTexture(mesh.texture).id)
                mesh.buffer.bind()
                mesh.buffer.draw()
            }
        }
    }

    fun endView() {
        byCaster.clear()
        used = 0
    }

    override fun close() {
        storage.forget()
        dispose()
    }

    private fun dispose() {
        endView()
        staging.forEach(ByteBufferBuilder::close)
        staging.clear()
        buffers.forEach(VertexBuffer::close)
        buffers.clear()
    }
}

internal class EntityCaster(val owner: Any, val position: Vec3, val bounds: AABB)

private object DiscardVertices : VertexConsumer {
    override fun addVertex(x: Float, y: Float, z: Float) = this
    override fun setColor(red: Int, green: Int, blue: Int, alpha: Int) = this
    override fun setUv(u: Float, v: Float) = this
    override fun setUv1(u: Int, v: Int) = this
    override fun setUv2(u: Int, v: Int) = this
    override fun setNormal(x: Float, y: Float, z: Float) = this
}
