@file:OptIn(ExperimentalSerializationApi::class)

package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import androidx.compose.runtime.Composable
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.nonNullOriginal
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.TextureSourceField
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.uiImageExtensions
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxTextureExtensions
import ru.hollowhorizon.hollowengine.client.ui.inspector.FieldHints
import ru.hollowhorizon.hollowengine.client.ui.inspector.SchemaControl
import ru.hollowhorizon.hollowengine.common.animation.DiscreteType
import ru.hollowhorizon.hollowengine.common.animation.DiscreteValue
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.ui.scene.TextureSource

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
    if (current is TextureSource) {
        val node = root?.resolveRelative(path) ?: return
        val extensions = if (field.name == "background" || field.name == "texture") uiImageExtensions else VfxTextureExtensions
        TextureSourceField(root, node, id, field.name, current, extensions = extensions, set = ::update)
        return
    }

    val annotations = field.schema?.annotations.orEmpty()
    val descriptor = codec.descriptor.nonNullOriginal
    val hints = FieldHints(
        asset = annotations.filterIsInstance<EditorAsset>().flatMap { it.extensions.toList() },
        multiline = annotations.any { it is EditorMultiline },
        bone = annotations.any { it is EditorBone },
        componentField = field.schema?.key,
        widget = (annotations + descriptor.annotations).filterIsInstance<EditorWidget>().firstOrNull()?.id,
    )
    @Suppress("UNCHECKED_CAST")
    SchemaControl(null, field.schema?.declaredType, codec as KSerializer<Any?>, descriptor,
        null, null, hints, current, id, hints.widget, ::update)
}
