package ru.hollowhorizon.hollowengine.client.scene

import net.minecraft.resources.ResourceLocation
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.client.vfx.render.SceneMeshDraw
import ru.hollowhorizon.hollowengine.client.vfx.render.meshes
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.ComponentActivity
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder
import ru.hollowhorizon.hollowengine.common.vfx.VfxBlend
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxLighting
import ru.hollowhorizon.hollowengine.common.vfx.VfxMaterialSpec

internal val ClientSceneContext.meshes: SceneMeshes?
    get() = systemFor(Mesh::class) as? SceneMeshes

internal class SceneMeshes : SceneDrawSystem {
    private val active = LinkedHashMap<SceneComponentKey, MeshBinding>()

    override val hasDraws: Boolean get() = active.isNotEmpty()

    override fun onStateChanged(binding: SceneComponentKey, state: ComponentActivity) {
        if (state == ComponentActivity.ACTIVE && (binding.value as? Mesh)?.geometry != null) {
            active.getOrPut(binding, ::MeshBinding)
        } else {
            active.remove(binding)
        }
    }

    override fun onValueChanged(binding: SceneComponentKey, value: Any) {
        if (value is Mesh && value.geometry != null) {
            if (binding.owner.isActive && binding.owner.componentEnabled(binding.id)) {
                active.getOrPut(binding, ::MeshBinding)
            }
        } else {
            active.remove(binding)
        }
    }

    override fun collect(frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        for ((key, binding) in active) {
            if (!key.owner.modelVisible || VfxBranch.drawsMesh(key.owner, key.id)) continue
            val mesh = key.value as? Mesh ?: continue
            if (mesh.geometry == null) continue
            binding.update(mesh)
            val draw = frame.meshes().submit(frame, key, binding.draw) ?: continue
            key.owner.worldTransform.copyTo(draw.matrix).mulLocal(sceneToView)
            draw.light = light
            frame.viewToPreview?.let { draw.matrix.mulLocal(it) }
        }
    }

    /** Combined scene-space bounds of active non-VFX scene meshes, or null when none are visible. */
    fun calculateBounds(): Bounds3f? {
        val builder = BoundsBuilder()
        for (key in active.keys) {
            if (!key.owner.modelVisible || VfxBranch.drawsMesh(key.owner, key.id)) continue
            val mesh = key.value as? Mesh ?: continue
            val local = mesh.localBounds() ?: continue
            builder.include(local, key.owner.worldTransform)
        }
        return builder.build()
    }

    private class MeshBinding {
        private var value: Mesh? = null
        lateinit var draw: SceneMeshDraw
            private set

        fun update(new: Mesh) {
            val geometry = new.geometry ?: return
            if (value == new) return
            val translucent = new.color.a < 1f
            val material = VfxMaterialSpec(
                texture = ResourceLocation.tryParse(new.texture)?.toString() ?: Mesh.WHITE_TEXTURE,
                blend = if (translucent) VfxBlend.BLEND else VfxBlend.OPAQUE,
                lighting = VfxLighting.WORLD,
                depthWrite = !translucent,
            )
            draw = SceneMeshDraw(material, geometry, new.color)
            value = new
        }
    }
}
