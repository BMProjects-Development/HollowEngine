package ru.hollowhorizon.hollowengine.client.scene

import net.minecraft.resources.ResourceLocation
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.render.RenderManager
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.client.vfx.render.MeshDraw
import ru.hollowhorizon.hollowengine.client.vfx.render.SceneMeshDraw
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.ComponentActivity
import ru.hollowhorizon.hollowengine.common.vfx.VfxBlend
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxLighting
import ru.hollowhorizon.hollowengine.common.vfx.VfxMaterialSpec

internal class SceneMeshes : SceneDrawSystem {
    private val active = LinkedHashMap<SceneComponentKey, MeshBinding>()

    override val hasDraws: Boolean get() = active.isNotEmpty()

    override fun onStateChanged(binding: SceneComponentKey, state: ComponentActivity) {
        if (state == ComponentActivity.ACTIVE) active.getOrPut(binding, ::MeshBinding)
        else active.remove(binding)
    }

    override fun collect(sceneToView: Matrix4fc, light: Int) {
        val scope = SceneMeshDraws.current() ?: return
        for ((key, binding) in active) {
            if (!scope.accepts(key) || !key.owner.modelVisible || VfxBranch.drawsMesh(key.owner, key.id)) continue
            val mesh = key.value as? Mesh ?: continue
            val draw = scope.place(key, binding.draw(mesh))
            key.owner.worldTransform.copyTo(draw.matrix).mulLocal(sceneToView)
            draw.light = light
            scope.viewToPreview?.let { draw.matrix.mulLocal(it) }
        }
    }

    private class MeshBinding {
        private var value: Mesh? = null
        private lateinit var draw: SceneMeshDraw

        fun draw(mesh: Mesh): SceneMeshDraw {
            if (value != mesh) {
                val translucent = mesh.color.a < 1f
                val material = VfxMaterialSpec(
                    texture = ResourceLocation.tryParse(mesh.texture)?.toString() ?: Mesh.WHITE_TEXTURE,
                    blend = if (translucent) VfxBlend.BLEND else VfxBlend.OPAQUE,
                    lighting = VfxLighting.WORLD,
                    depthWrite = !translucent,
                )
                draw = SceneMeshDraw(material, mesh.geometry, mesh.color)
                value = mesh
            }
            return draw
        }
    }
}

/** Collects surface submissions for one view. A preview can be rendered inside the world view. */
internal object SceneMeshDraws {
    internal class View(val viewToPreview: Matrix4fc? = null) {
        private val draws = LinkedHashMap<SceneComponentKey, SceneMeshDraw>()

        fun accepts(key: SceneComponentKey): Boolean = key !in draws

        fun place(key: SceneComponentKey, draw: SceneMeshDraw): SceneMeshDraw {
            val submitted = if (viewToPreview == null) draw else SceneMeshDraw(draw.material, draw.geometry, draw.color)
            draws[key] = submitted
            return submitted
        }

        fun drainTo(destination: MutableList<MeshDraw>) {
            destination.addAll(draws.values)
            clear()
        }

        fun clear() = draws.clear()
    }

    private val world = View()
    private var preview: View? = null

    fun current(): View? = preview ?: world.takeIf { RenderManager.isWorldPass && !RenderManager.isShadowPass }

    fun clearWorld() = world.clear()

    fun drainWorldTo(destination: MutableList<MeshDraw>) = world.drainTo(destination)

    fun <T> capturing(
        destination: MutableList<MeshDraw>,
        viewToPreview: Matrix4fc,
        draw: () -> T,
    ): T {
        val previous = preview
        val captured = View(viewToPreview)
        preview = captured
        try {
            return draw().also { captured.drainTo(destination) }
        } finally {
            preview = previous
        }
    }
}
