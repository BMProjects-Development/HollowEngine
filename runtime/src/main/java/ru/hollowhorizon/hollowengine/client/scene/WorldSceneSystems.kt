package ru.hollowhorizon.hollowengine.client.scene

import net.minecraft.client.Minecraft
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4d
import org.joml.Matrix4dc
import org.joml.Quaternionf
import ru.hollowhorizon.hollowengine.client.render.RenderManager
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.WorldCameraPreviewRenderer
import ru.hollowhorizon.hollowengine.common.colliders.hostPosition
import ru.hollowhorizon.hollowengine.common.colliders.hostRotation
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderLevelStageEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderStage
import ru.hollowhorizon.hollowengine.common.scene.Scene
import java.util.*

/**
 * A scene-scoped client system updated each world render pass while it still has active work.
 */
interface WorldSceneSystem {
    /** Skips shadow passes and offscreen camera previews when `true`. */
    val mainPassOnly: Boolean get() = false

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

    @SubscribeEvent(5)
    fun onUpdateWorldSystems(event: RenderLevelStageEvent) {
        if (event.stage != RenderStage.AFTER_SKY || systems.isEmpty()) return
        val level = Minecraft.getInstance().level ?: return
        val auxiliaryPass = RenderManager.isShadowPass || WorldCameraPreviewRenderer.isRendering
        val cameraPosition = event.camera.position
        for ((system, scene) in systems.entries.toList()) {
            if (system.shouldRemove() || scene.isClosed) {
                systems.remove(system)
                continue
            }
            if (system.mainPassOnly && auxiliaryPass) continue
            val host = scene.context.capability(Entity::class) ?: continue
            if (host.level() !== level) continue
            val position = hostPosition(host, event.partialTick)
            val hostRot = hostRotation(host, event.partialTick)
            sceneToWorld.translation(position.x, position.y, position.z)
                .rotate(rotation.set(hostRot.x, hostRot.y, hostRot.z, hostRot.w))
            system.updateWorld(scene, host, sceneToWorld, cameraPosition)
        }
    }
}
