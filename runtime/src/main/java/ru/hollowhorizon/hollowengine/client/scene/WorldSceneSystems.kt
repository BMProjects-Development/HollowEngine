package ru.hollowhorizon.hollowengine.client.scene

import net.minecraft.client.Minecraft
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4d
import org.joml.Matrix4dc
import org.joml.Quaternionf
import ru.hollowhorizon.hollowengine.client.vfx.SceneVfxEffects
import ru.hollowhorizon.hollowengine.common.colliders.hostPosition
import ru.hollowhorizon.hollowengine.common.colliders.hostRotation
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.scene.Scene
import java.util.*

/**
 * A scene-scoped client system advanced once before any world camera renders.
 */
interface WorldSceneSystem {
    /** Returns `true` when this system no longer has any active work and should unregister itself. */
    fun shouldRemove(): Boolean

    fun updateWorld(scene: Scene, host: Entity, sceneToWorld: Matrix4dc, cameraPosition: Vec3)
}

/**
 * Shared render-pass loop for active world [WorldSceneSystem] instances (spatial sounds, standalone VFX, etc.).
 */
@ClientOnly
internal object WorldSceneSystems {
    private val systems = IdentityHashMap<WorldSceneSystem, Scene>()
    private val sceneToWorld = Matrix4d()
    private val rotation = Quaternionf()

    fun register(scene: Scene, system: WorldSceneSystem) {
        systems[system] = scene
    }

    fun unregister(system: WorldSceneSystem) {
        systems.remove(system)
    }

    fun activeCountOf(type: Class<out WorldSceneSystem>): Int = systems.keys.count { type.isInstance(it) }

    internal fun forEachEffect(action: (SceneVfxEffects, Entity) -> Unit) {
        for ((system, scene) in systems) {
            if (system !is SceneVfxEffects || system.viewEffects.isEmpty() || scene.isClosed) continue
            val host = scene.extensionOrNull(Entity::class) ?: continue
            if (!host.isRemoved) action(system, host)
        }
    }

    fun update(cameraPosition: Vec3, partialTick: Float) {
        if (systems.isEmpty()) return
        val level = Minecraft.getInstance().level ?: return
        for ((system, scene) in systems.entries.toList()) {
            if (system.shouldRemove() || scene.isClosed) {
                systems.remove(system)
                continue
            }
            val host = scene.extensionOrNull(Entity::class) ?: continue
            if (host.level() !== level) continue
            val position = hostPosition(host, partialTick)
            val hostRot = hostRotation(host, partialTick)
            sceneToWorld.translation(position.x, position.y, position.z)
                .rotate(rotation.set(hostRot.x, hostRot.y, hostRot.z, hostRot.w))
            system.updateWorld(scene, host, sceneToWorld, cameraPosition)
        }
    }
}
