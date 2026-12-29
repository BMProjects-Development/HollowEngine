@file:OptIn(ExperimentalSerializationApi::class)

package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import androidx.compose.runtime.Composable
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.nonNullOriginal
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.TextureSourceField
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.uiImageExtensions
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetRegistry
import ru.hollowhorizon.hollowengine.client.ui.inspector.FieldHints
import ru.hollowhorizon.hollowengine.client.ui.inspector.SchemaControl
import ru.hollowhorizon.hollowengine.common.animation.DiscreteType
import ru.hollowhorizon.hollowengine.common.animation.DiscreteValue
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.textures.TextureSource

@Composable
internal fun DiscreteKeyEditor(
    id: String, field: ComponentFields.Field, root: SceneObject?, path: List<String>,
    value: DiscreteValue, set: (DiscreteValue) -> Unit,
) {
    val type = field.type as DiscreteType<*>
    val codec = type.serializer(field.schema, field.current) ?: return
    val current = value.decode(codec) ?: field.current
    fun update(next: Any?) {
        if (next != null) type.encode(next, field.schema)?.let(set)
    }
    val annotations = field.schema?.annotations.orEmpty()
    val assets = annotations.filterIsInstance<EditorAsset>().flatMap { it.extensions.toList() }
    if (current is TextureSource) {
        val node = root?.resolveRelative(path) ?: return
        val extensions = assets.ifEmpty { if (field.name == "background") uiImageExtensions else EditorAssetRegistry.textureExtensions }
        val presets = extensions == EditorAssetRegistry.textureExtensions
        TextureSourceField(root, node, id, field.name, current, extensions = extensions, presets = presets, set = ::update)
        return
    }

    val descriptor = codec.descriptor.nonNullOriginal
    val hints = FieldHints(
        asset = assets,
        multiline = annotations.any { it is EditorMultiline },
        bone = annotations.any { it is EditorBone },
        componentField = field.schema?.key,
        widget = (annotations + descriptor.annotations).filterIsInstance<EditorWidget>().firstOrNull()?.id,
    )
    @Suppress("UNCHECKED_CAST")
    SchemaControl(null, field.schema?.declaredType, codec as KSerializer<Any?>, descriptor,
        null, null, hints, current, id, hints.widget, ::update)
}
