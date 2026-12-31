package ru.hollowhorizon.hollowengine.client.render.volumetric

import org.joml.Matrix4f
import org.joml.Vector2f
import org.joml.Vector3f
import org.joml.Vector4f
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.v2.MeshMaterialBinding
import ru.hollowhorizon.hollowengine.client.models.internal.v2.resolve
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLight
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLightFrame
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxRibbonDraw
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.textures.availableTexture
import ru.hollowhorizon.hollowengine.common.utils.MutableColor
import java.util.IdentityHashMap
import kotlin.math.abs

/** Light-attached materials are optional. Ordinary sources still light all shared media. */
internal class VolumeSources {
    private val base = PbrMaterial()
    private val default = MaterialRef.Resource(DEFAULT_BEAM_MATERIAL)
    private val bindings = IdentityHashMap<LightSource, MeshMaterialBinding>()
    private val sampled = IdentityHashMap<LightSource, PbrMaterial?>()

    private fun material(source: LightSource): PbrMaterial? {
        val owner = source.sceneObject ?: return null
        val ref = source.volume.material.takeUnless { it === MaterialRef.Default } ?: default
        val instance = if (ref is MaterialRef.Instance) ref.target.resolve<MaterialInstance>(owner)
            ?.takeIf { it.availableTexture(owner.scene) } ?: return null else null
        val actor = instance ?: source
        val clock = actor.owner.componentSet.entry(actor.componentId)?.clipClock
        val material = bindings.getOrPut(source, ::MeshMaterialBinding)
            .resolve(base, instance, ref, clock, instance?.sceneObject ?: owner)
        if (ShaderMaterials.read(material.surface.graph)?.hasVolume != true) return null
        return material.forDraw(1f, false)
    }

    fun begin() {
        sampled.clear()
    }

    fun lights(frame: SceneLightFrame, into: VolumeRenderer) {
        for (light in frame.lights) {
            val source = light.volumeSource ?: continue
            if (light.record < 0) continue
            if (source !in sampled) sampled[source] = material(source)
            val material = sampled[source] ?: continue
            into.enqueue(light, lightPart(frame, light, material, source.volume.shared))
        }
        bindings.keys.retainAll(sampled.keys)
    }

    fun clear() {
        bindings.clear()
        sampled.clear()
    }

    private fun lightPart(frame: SceneLightFrame, light: SceneLight, material: PbrMaterial, shared: Boolean): VolumePart {
        val matrix = Matrix4f(frame.viewMatrix).translate(light.position)
        if (light.isSpot) {
            val front = Vector3f(light.direction).negate()
            val up = front.cross(light.projectorRight, Vector3f())
            matrix.rotateTowards(front, up)
        }
        val sy = light.projector?.slopeY ?: 0f
        val parameters = Vector4f(light.range, light.outerCos, sy * light.frameAspect, sy)
        return VolumePart(material, VolumeShape.LIGHT, matrix, parameters = parameters, beam = if (shared) -1 else light.record)
    }

    /** Draw a strip as the union of tapered segments. It never follows the billboard's camera-facing normal. */
    fun ribbon(view: Matrix4f, draw: VfxRibbonDraw, into: VolumeRenderer, time: Float) {
        val material = draw.material.resolve(base).forDraw(1f, false).copy(clipTime = time)
        val color = material.color
        val p = draw.points
        val window = draw.options.uv.run {
            if (draw.repeat) Vector4f(u0, 0f, width, 1f) else Vector4f(u0, v0, width, height)
        }
        val linear = MutableColor()
        fun tint(start: Int): Vector4f {
            linear.set(p[start+4], p[start+5], p[start+6], p[start+7]).toLinear(linear)
            return Vector4f(linear.r * color.r, linear.g * color.g, linear.b * color.b, linear.a * color.a)
        }
        for (i in 0 until draw.stripCount) {
            val key = Any()
            val start = draw.strips[i * 2]
            for (j in 1 until draw.strips[i * 2 + 1]) {
                val b = (start + j) * VfxRibbonDraw.STRIDE
                val a = b - VfxRibbonDraw.STRIDE
                val direction = Vector3f(p[b]-p[a], p[b+1]-p[a+1], p[b+2]-p[a+2])
                val length = direction.length()
                if (!(length > 1e-6f) || maxOf(p[a+3], p[b+3]) <= 0f) continue
                direction.div(length)
                val up = if (abs(direction.y) > 0.99f) Vector3f(1f,0f,0f) else Vector3f(0f,1f,0f)
                val matrix = Matrix4f(view).translate(p[a],p[a+1],p[a+2]).rotateTowards(direction, up)
                into.enqueue(key, VolumePart(material, VolumeShape.SEGMENT, matrix,
                    parameters = Vector4f(p[a+3], p[b+3], length, 0f), startColor = tint(a), endColor = tint(b),
                    path = Vector4f(p[a+11], p[b+11], p[a+10], p[b+10]),
                    ribbonV = Vector2f(p[a+8], p[b+8]), uvWindow = window))
            }
        }
    }
}
