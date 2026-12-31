package ru.hollowhorizon.hollowengine.common.ui.scene

import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneFieldDelta
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneFieldSync
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneSyncUpdate
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScript
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import java.util.UUID

@Serializable
data class WidgetSubscription(val widget: SceneAddress, @Serializable(with = ForUuid::class) val token: UUID)

/** Both sides already have the authored scene. Only script fields and click permissions cross the wire. */
@Serializable
class SceneScriptUpdate(
    val fields: List<SceneFieldDelta>,
    val subscriptions: List<WidgetSubscription>?,
) {
    fun applyTo(scene: Scene) {
        if (fields.isNotEmpty()) SceneSyncUpdate(fields = fields).applyTo(scene)
        if (subscriptions != null) scene.extension(::SceneWidgetInput).replaceRemote(scene, subscriptions)
    }
}

class SceneScriptSync(private val scene: Scene) : AutoCloseable {
    private val fields = SceneFieldSync()
    private var structural = true
    private val listener = scene.onChanged.register { event ->
        when (event) {
            is SceneChangedEvent.Hierarchy -> structural = true
            is SceneChangedEvent.Component -> {
                if (event.change !is ComponentChange.Properties) structural = true
                else if (event.owner.component(event.id) is NodeScript) fields.record(event)
            }
            else -> Unit
        }
    }

    fun snapshot(): SceneScriptUpdate {
        val values = mutableListOf<SceneFieldDelta>()
        fun visit(owner: ComponentOwner) {
            for ((id, value) in owner.components) {
                if (value is NodeScript && !owner.isLocal(id))
                    fields.encode(SceneComponentRef(owner, id), null)?.let(values::add)
            }
            if (owner is SceneObject) owner.children.forEach(::visit)
        }
        visit(scene)
        scene.children.forEach(::visit)
        return SceneScriptUpdate(values, scene.extensionOrNull<SceneWidgetInput>()?.subscriptions().orEmpty())
    }

    fun drain(): SceneScriptUpdate? {
        val changed = fields.drain(scene)
        if (!structural) return changed?.let { SceneScriptUpdate(it.fields, null) }
        structural = false
        return snapshot()
    }

    override fun close() = listener.close()
}
