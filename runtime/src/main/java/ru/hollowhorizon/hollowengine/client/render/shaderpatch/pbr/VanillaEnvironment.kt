package ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr

import org.joml.Matrix3f
import org.joml.Vector3f
import org.joml.Vector4f
import org.lwjgl.opengl.GL33.*
import org.lwjgl.system.MemoryStack
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLights
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.MaterialBindings
import ru.hollowhorizon.hollowengine.client.shadergraph.ModelProperties.ENVIRONMENT_MAP
import ru.hollowhorizon.hollowengine.common.utils.rl

private val sun = ModelTexture.of("minecraft:textures/environment/sun.png".rl)
private val moon = ModelTexture.of("minecraft:textures/environment/moon_phases.png".rl)

internal fun MaterialBindings.vanillaEnvironment() {
    sharedUniform<Boolean>("he_Studio") { location ->
        glUniform1i(location, if (SceneLights.studio) 1 else 0)
    }
    // Both the reflected direction and the studio diffuse term can be folded away.
    expression {
        sharedUniform<Matrix3f>("he_ViewToWorld") { location ->
            MemoryStack.stackPush().use { stack ->
                glUniformMatrix3fv(location, false, SceneLights.viewToWorld.get(stack.mallocFloat(9)))
            }
        }
    }
    // A fully occluded surface can eliminate the sky independently of studio lighting.
    expression {
        sharedUniform<Vector3f>("he_SkyColor") { location ->
            val sky = SceneLights.sky
            if (sky == null) glUniform3f(location, 0f, 0f, 0f)
            else glUniform3f(location, sky.color.x.toFloat(), sky.color.y.toFloat(), sky.color.z.toFloat())
        }
        sharedUniform<Vector4f>("he_Celestial") { location ->
            val sky = SceneLights.sky
            if (sky == null) glUniform4f(location, 0f, 0f, 0f, 0f)
            else glUniform4f(location, sky.sunX, sky.sunY, sky.moonPhase.toFloat(), sky.visibility)
        }
    }
    expression {
        sharedTexture("he_Sun") { sun.textureId() }
        sharedTexture("he_Moon") { moon.textureId() }
    }
    expression {
        sampler("he_Panorama", ENVIRONMENT_MAP)
        uniform<Int>("he_HasPanorama") { location, material ->
            glUniform1i(location, if (ENVIRONMENT_MAP in material.maps) 1 else 0)
        }
    }
}
