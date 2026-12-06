package ru.hollowhorizon.hollowengine.common.coroutines

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import net.minecraft.server.MinecraftServer
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.addons.project.remote.RemoteProjectService
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.ServerWorldObjects
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.npcs.registry.ServerNpcs
import ru.hollowhorizon.hollowengine.common.registry.WorldRegistryDiff
import ru.hollowhorizon.hollowengine.common.registry.WorldRegistrySnapshotStore
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneComponentData
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scripting.compiling.SharedScriptClasses
import ru.hollowhorizon.hollowengine.common.scripting.execution.ScriptRunService
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScriptRuntime
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeStopRegistry
import ru.hollowhorizon.hollowengine.common.scripting.nodes.canonicalNodePath
import java.nio.file.Path
import kotlin.reflect.KClass

class ServerRuntimeContext(
    private val server: MinecraftServer,
    levelRoot: Path,
) {
    val scope: CoroutineScope =
        CoroutineScope(server.dispatcher + SupervisorJob(server.coroutineScope.coroutineContext[Job]))
    internal val nodeStops = NodeStopRegistry()
    private val sceneState: Scene = Scene(object : SceneContext {
        override val side = LogicalSide.SERVER
        override val enforcesCapabilities: Boolean get() = true

        @Suppress("UNCHECKED_CAST")
        override fun <T : Any> capability(type: KClass<T>): T? = when {
            type == CoroutineScope::class -> scope as T
            type.java.isInstance(server) -> type.java.cast(server)
            else -> null
        }
    })
    internal val remoteProject by lazy { RemoteProjectService() }
    val scriptRuns = ScriptRunService(server, scope, sceneState)
    val npcs = ServerNpcs(server, levelRoot.resolve("hollowengine").resolve("npcs.dat"))
    val worldObjects = ServerWorldObjects(server, levelRoot.resolve("hollowengine").resolve("world-objects.dat"))
    internal val registrySnapshots =
        WorldRegistrySnapshotStore(WorldRegistrySnapshotStore.snapshotFile(levelRoot))
    private var disposed = false

    val registryDiff: WorldRegistryDiff get() = registrySnapshots.lastDiff

    /** Recomputes missing-type warnings against the retained baseline using live registrations. */
    fun currentRegistryDiff(): WorldRegistryDiff = registrySnapshots.currentDiff()

    val scene: Scene
        get() {
            check(!disposed) { "Server runtime has been disposed" }
            return sceneState
        }

    internal fun checkRegistrySnapshots(): WorldRegistryDiff {
        val diff = registrySnapshots.loadAndCheck()
        registrySnapshots.save()
        if (diff.hasMissing) {
            HollowEngine.LOGGER.warn("{}", diff.formatWarningLog(server.isDedicatedServer))
        } else if (diff.hasAdded) {
            HollowEngine.LOGGER.info("{}", diff.formatAdditionsLog())
        }
        return diff
    }

    fun serialize(tag: CompoundTag) {
        val components = SceneComponentData.write(sceneState, syncOnly = false)
        if (!components.isEmpty) tag.put(SCENE_COMPONENTS_KEY, components)
        registrySnapshots.save()
    }

    fun deserialize(tag: CompoundTag) {
        if (tag.contains(SCENE_COMPONENTS_KEY, Tag.TAG_COMPOUND.toInt())) {
            SceneComponentData.apply(sceneState, tag.getCompound(SCENE_COMPONENTS_KEY), syncOnly = false)
        }
        val legacyKey = when {
            tag.contains(LEGACY_NODES_KEY, Tag.TAG_COMPOUND.toInt()) -> LEGACY_NODES_KEY
            tag.contains(LEGACY_COMPONENTS_KEY, Tag.TAG_COMPOUND.toInt()) -> LEGACY_COMPONENTS_KEY
            else -> null
        } ?: return
        val legacyNodes = tag.getCompound(legacyKey)
        val existing = NodeScriptRuntime.paths(sceneState)
        legacyNodes.allKeys.forEach { key ->
            if (canonicalNodePath(key) in existing) return@forEach
            runCatching {
                NodeScriptRuntime.start(
                    owner = sceneState,
                    path = key,
                    saved = legacyNodes.getCompound(key),
                    entry = null,
                    compiled = null,
                    discardOnFailure = true,
                )
            }.onFailure {
                HollowEngine.LOGGER.error("Error while migrating server node '$key'", it)
            }
        }
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        try {
            npcs.close()
        } finally {
            try {
                worldObjects.close()
            } finally {
                try {
                    registrySnapshots.close()
                } finally {
                    try {
                        stopScripts()
                    } finally {
                        try {
                            sceneState.close()
                        } finally {
                            SharedScriptClasses.clearInstances()
                        }
                    }
                }
            }
        }
    }

    internal fun stopScripts() {
        scriptRuns.dispose()
        try {
            NodeScriptRuntime.detachAll(sceneState)
        } finally {
            scope.cancel()
        }
    }

    private companion object {
        const val SCENE_COMPONENTS_KEY = "sceneComponents"
        const val LEGACY_NODES_KEY = "nodes"
        const val LEGACY_COMPONENTS_KEY = "components"
    }
}

val MinecraftServer.runtimeContext get() = ServerRuntimeState.context(this)
