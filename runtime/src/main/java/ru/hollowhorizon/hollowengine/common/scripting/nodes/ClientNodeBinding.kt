package ru.hollowhorizon.hollowengine.common.scripting.nodes

import kotlinx.serialization.SerialName
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.api.Local
import ru.hollowhorizon.hollowengine.api.Persistent
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorHidden
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptId
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry
import ru.hollowhorizon.hollowengine.common.ui.scene.UiCompatible

/** Server representation of a client-only node. Its class need not exist on this distribution. */
@Registerable
@EditorHidden
@AllowMultiple
@RequiresExtension(ComponentOwner::class)
@SerialName("hollowengine:client_node_binding")
internal class ClientNodeBinding(@Persistent var path: String = "") : Component(), UiCompatible {
    @Local var fields = CompoundTag()

    val scriptId: ScriptId get() = ScriptRegistry.parse(path)

    override fun onSave(tag: CompoundTag) {
        if (!fields.isEmpty) tag.put("data", fields.copy())
    }

    override fun onLoad(tag: CompoundTag) {
        fields = tag.getCompound("data").copy()
    }
}
