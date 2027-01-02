package ru.hollowhorizon.hollowengine.addons.narrative.ide

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.addons.narrative.generated.Lang
import ru.hollowhorizon.hollowengine.addons.narrative.ide.graph.StoryRowField
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorIconButton
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFontSize
import ru.hollowhorizon.hollowengine.client.ui.widgets.ColorPicker
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiCodeEditor
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.generated.Assets as CoreAssets

private const val WIDTH = 560
private const val HEIGHT = 340
private const val OPAQUE = 0xFF shl 24
private const val HEX = 16

/** Kotlin of a field opened in a full editor. */
class StoryCodeField(val key: StoryFieldKey, val title: String, val value: String, val write: (String) -> Unit)

/** The full editor of [field], with line numbers and everything analysis knows. Every change is written at once. */
@Composable
internal fun StoryCodeDialog(state: StoryEditorState, field: StoryCodeField) {
    var text by remember(field) { mutableStateOf(field.value) }
    val expected = StoryInsight.expected(state, field.key)
    Popup(
        anchorBounds = LocalUiViewport.current,
        alignment = UiPopupAlignment.Centered,
        id = "story-code-dialog",
        tags = listOf("dropdown-popup", "story-code-dialog"),
        layer = 100,
        modal = true,
        onDismiss = { state.codeField = null },
    ) {
        Column(tags = listOf("story-code-frame"), modifier = Modifier.size(WIDTH.px, HEIGHT.px)) {
            Row(tags = listOf("story-code-head")) {
                Text(field.title, tags = listOf("story-code-title"), modifier = Modifier.grow(1f))
                expected?.let { Text(it, tags = listOf("story-code-type")) }
                InspectorIconButton(CoreAssets.Hollowengine.Textures.Gui.Icons.CLOSE_ID, Lang.Hollowengine.Gui.Ide.Story.Code.CLOSE.lang, id = "story-code-close") {
                    state.codeField = null
                }
            }
            Box(tags = listOf("story-code-body"), modifier = Modifier.size(100.percent, 0.px).grow(1f)) {
                UiCodeEditor(
                    value = text,
                    onChange = {
                        text = it
                        field.write(it)
                    },
                    insight = StoryInsight.field(state, field.key, text),
                    readOnly = state.context?.readOnly == true,
                    fontSize = HollowIdeFontSize.size,
                    id = "story-code-editor",
                    modifier = Modifier.size(100.percent, 100.percent).onScroll { event ->
                        if (!event.isCtrlDown()) return@onScroll
                        HollowIdeFontSize.zoom(event.rawScrollY)
                        event.consume()
                    },
                )
            }
        }
    }
}

/** The color of [field], written as `#RRGGBB` as it is picked. */
@Composable
internal fun StoryColorDialog(state: StoryEditorState, field: StoryRowField) {
    var color by remember(field.key) { mutableStateOf(storyColor(field.value)) }
    Popup(
        anchorBounds = LocalUiViewport.current,
        alignment = UiPopupAlignment.Centered,
        id = "story-color-dialog",
        tags = listOf("dropdown-popup", "story-color-dialog"),
        layer = 100,
        modal = true,
        onDismiss = { state.colorField = null },
    ) {
        ColorPicker(
            color,
            {
                color = it
                field.write(hex(it))
            },
            showAlpha = false,
            id = "story-color-picker",
        )
    }
}

/** The color a field of `#RRGGBB` holds. */
internal fun storyColor(value: String): Color =
    value.trim().removePrefix("#").toIntOrNull(HEX)?.let { Color.fromArgb(OPAQUE or it) } ?: Color.BLACK

private fun hex(color: Color) = "#" + color.toHexString(inclAlpha = false).uppercase()
