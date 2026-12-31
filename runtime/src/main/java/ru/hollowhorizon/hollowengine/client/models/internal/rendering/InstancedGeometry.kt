package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.renderer.ShaderInstance
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.*
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper
import java.util.Collections
import java.util.IdentityHashMap
import java.util.WeakHashMap

/** Shares the instance layout between packed model parts and individual mesh buffers. */
abstract class InstancedGeometry {
    private val bindings = IdentityHashMap<ShaderInstance, ShaderBinding>()
    internal abstract fun pointVertices(inputs: ShaderBindings)
    internal abstract fun fixedVao(): Int
    internal abstract fun restoreUv()
    private var atlas: FixedMeshUv? = null
    protected open val indexed get() = true

    internal fun drawInstanced(
        key: StaticBatchKey, program: ShaderVariantProgram,
        instances: List<StaticInstance>, layout: InstancedShaderLayoutMode,
    ) {
        val (part, material, slot) = key
        val shader = program.shader
        val inputs = program.bindings
        val binding = bindings.getOrPut(shader) { bind(inputs) }
        material.bind(shader, -1)

        GL33.glUniform1i(inputs.uniformLocation(SLOT_COUNT_UNIFORM), key.slotCount)
        RenderSystem.glBindVertexArray(binding.vao)
        val limit = StaticInstanceData.batchLimit(key.slotCount, inputs.maxBufferTexels)
        for (first in instances.indices step limit) {
            val count = minOf(limit, instances.size - first)
            StaticInstanceData.upload(key, instances, layout, first, count)
            val length = slot?.indexCount ?: part.indexCount
            val offset = slot?.firstIndex ?: part.firstIndex
            if (indexed) GL33.glDrawElementsInstanced(GL33.GL_TRIANGLES, length, GL33.GL_UNSIGNED_INT,
                offset * Int.SIZE_BYTES.toLong(), count)
            else GL33.glDrawArraysInstanced(GL33.GL_TRIANGLES, offset, length, count)
        }
        RenderSystem.glBindVertexArray(0)
    }

    /**
     * Draws [instances] of a part slot by slot with a shader that takes one model-view matrix, for when a shader pack
     * program could not be made to read the buffer texture.
     */
    fun drawEach(key: StaticBatchKey, shader: ShaderInstance, instances: List<StaticInstance>, layout: InstancedShaderLayoutMode) {
        val (part, material, selected) = key
        material.bind(shader, FIXED_COLOR_LOCATION)
        RenderSystem.glBindVertexArray(fixedVao())
        val normalUniform = shader.getUniform("NormalMat")
        val window = ShaderVariants.writer(shader)?.window
        val scratch = SlotTransform()
        try {
            instances.forEach { instance ->
                instance.bindColor(FIXED_COLOR_LOCATION)
                GL33.glVertexAttribI2i(FIXED_OVERLAY_LOCATION, instance.overlay and FFFF, instance.overlay shr 16 and FFFF)
                GL33.glVertexAttribI2i(FIXED_LIGHT_LOCATION, instance.light and FFFF, instance.light shr 16 and FFFF)
                if (ENTITY_LOCATION != -1) {
                    GL33.glVertexAttribI3i(ENTITY_LOCATION, instance.entityInfo.entity, instance.entityInfo.blockEntity, instance.entityInfo.item)
                }
                val first = selected?.local ?: 0
                for (index in first until first + key.slotCount) {
                    val slot = part.slots[index]
                    if (!instance.isDrawn(slot)) continue
                    val stream = instance.stream
                    if (window != null) {
                        if (stream == null) GL33.glUniform4f(window, 0f, 0f, 1f, 1f)
                        else {
                            val at = instance.index * 4
                            GL33.glUniform4f(window, stream.uv[at], stream.uv[at + 1], stream.uv[at + 2], stream.uv[at + 3])
                        }
                    } else if (stream != null && slot.uv != null && stream.hasWindow(instance.index)) {
                        val uv = atlas ?: FixedMeshUv().also { atlas = it }
                        uv.bind(slot, stream, instance.index)
                    } else resetUv()
                    val transform = instance.slotTransform(slot.local, layout, scratch)
                    shader.MODEL_VIEW_MATRIX?.set(transform.modelView)
                    shader.MODEL_VIEW_MATRIX?.upload()
                    normalUniform?.set(transform.normal)
                    normalUniform?.upload()
                    if (indexed) GL33.glDrawElements(GL33.GL_TRIANGLES, slot.indexCount, GL33.GL_UNSIGNED_INT, slot.firstIndex * Int.SIZE_BYTES.toLong())
                    else GL33.glDrawArrays(GL33.GL_TRIANGLES, slot.firstIndex, slot.indexCount)
                }
            }
        } finally {
            resetUv()
            RenderSystem.glBindVertexArray(0)
        }
    }

    private fun resetUv() {
        if (atlas?.unbind() == true) restoreUv()
    }

    private fun bind(inputs: ShaderBindings): ShaderBinding {
        val previousVao = GL33.glGetInteger(GL33.GL_VERTEX_ARRAY_BINDING)
        val vao = GL33.glGenVertexArrays()
        GL33.glBindVertexArray(vao)
        pointVertices(inputs)
        StaticInstanceData.pointInstanceAttributes(inputs)
        GL33.glBindVertexArray(previousVao)
        GEOMETRIES.add(this)
        return ShaderBinding(vao)
    }

    protected fun clearBindings() {
        bindings.values.forEach { GL33.glDeleteVertexArrays(it.vao) }
        bindings.clear()
        atlas?.close()
        atlas = null
        GEOMETRIES -= this
    }

    private class ShaderBinding(val vao: Int)

    companion object {
        internal const val FIXED_UV_LOCATION = 2
        private const val FFFF = 0xffff
        private const val FIXED_COLOR_LOCATION = 1
        private const val FIXED_OVERLAY_LOCATION = 3
        private const val FIXED_LIGHT_LOCATION = 4
        private val ENTITY_LOCATION = IrisHelper.entityAttributeLocation("iris_Entity")
        private val GEOMETRIES = Collections.newSetFromMap(WeakHashMap<InstancedGeometry, Boolean>())

        fun invalidateBindings(shaders: Collection<ShaderInstance>) {
            if (shaders.isEmpty()) return
            val retired = Collections.newSetFromMap(IdentityHashMap<ShaderInstance, Boolean>())
            retired.addAll(shaders)
            for (geometry in GEOMETRIES) {
                if (geometry.bindings.isEmpty()) continue
                val iterator = geometry.bindings.entries.iterator()
                while (iterator.hasNext()) {
                    val binding = iterator.next()
                    if (binding.key !in retired) continue
                    GL33.glDeleteVertexArrays(binding.value.vao)
                    iterator.remove()
                }
            }
        }
    }
}
