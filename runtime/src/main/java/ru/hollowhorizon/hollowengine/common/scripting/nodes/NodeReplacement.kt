package ru.hollowhorizon.hollowengine.common.scripting.nodes

import kotlinx.coroutines.cancel
import net.minecraft.server.MinecraftServer
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.schema.ComponentCodec
import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.api.schema.schema
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*

internal object NodeReplacement {
    fun refresh(side: LogicalSide, server: MinecraftServer? = null) {
        for (scene in Scene.liveScenes(side)) {
            if (server != null && scene.extensionOrNull<MinecraftServer>() !== server) continue
            val scripts = scene.extensionOrNull<SceneScriptCoordinator>()?.scripts?.toList().orEmpty()
            for (script in scripts) {
                if (script.isDestroyed) continue
                val type = NodeTypes.lookup(script.scriptId)
                if (type?.factory?.runsOn(side) != true) {
                    script.activation.suspendInstance()
                    continue
                }
                if (type.type.java == script.javaClass) {
                    script.activation.resume()
                    continue
                }
                if (side == LogicalSide.CLIENT && script.binding.remoteVersion != null &&
                    type.factory.version != script.binding.remoteVersion) {
                    script.owner.detachInternal(script.componentId, recordDefaultRemoval = false)
                    continue
                }
                runCatching { replace(script, type) }.onFailure {
                    HollowEngine.LOGGER.error("Cannot replace node '{}'", script.path, it)
                }
            }
            if (side == LogicalSide.CLIENT) scene.extensionOrNull<NodeReplicas>()?.restore(scene)
        }
    }

    fun replace(script: NodeScript, type: ComponentType<*>) {
        val owner = script.owner
        val id = script.componentId
        val factory = type.factory as NodeFactory
        require(factory.runsOn(script.side) && type.rules.acceptsOwner(owner))
        require(ComponentHierarchy.attachmentProblem(owner, type.type.java, replacing = id) == null)
        script.activation.afterStop {
            val state = script.saveSection()
            val next = factory.instantiate(owner, id, state)
            next.binding.remoteVersion = script.binding.remoteVersion
            try {
                transfer(script, next)
                owner.componentSet.replaceInstance(id, script, next)
            } catch (failure: Throwable) {
                if (owner.component(id) !== next) next.binding.scope.cancel()
                throw failure
            }
        }
    }

    /** Round-trip each cell through its codec so values cannot retain the old script class loader. */
    internal fun transfer(old: NodeScript, next: NodeScript) {
        val source = old as GeneratedAccess
        val target = next as GeneratedAccess
        val before = old.schema()
        val after = next.schema()
        val writer = ComponentCodec<Any>("NodeReload", before.configuration)
        val reader = ComponentCodec<Any>("NodeReload", after.configuration)
        for (field in after.configuration) {
            val previous = before[field.key] ?: continue
            if (previous.codec?.descriptor?.serialName != field.codec?.descriptor?.serialName) continue
            runCatching {
                val encoded = writer.saveFields(setOf(field.key), source::heRead)
                val decoded = reader.readFields(encoded)
                if (field.index in decoded) target.heAssign(field.index, decoded[field.index])
            }.onFailure { HollowEngine.LOGGER.warn("Cannot migrate field '{}' of '{}'", field.key, old.path, it) }
        }
    }
}
