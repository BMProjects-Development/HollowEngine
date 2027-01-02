package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetRegistry
import ru.hollowhorizon.hollowengine.client.ui.style.*
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterMask.Input
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import java.util.UUID
import ru.hollowhorizon.hollowengine.generated.Lang

@Composable
internal fun ApplicationMaskFields(
    state: SceneEditorState, node: SceneObject, id: UUID, mask: UiFilterMask?, set: (UiFilterMask?) -> Unit,
) {
    var open by remember(id) { mutableStateOf(false) }
    val input = mask?.input
    val current = when (input) {
        null -> "mask_off"
        Input.SourceAlpha -> "mask_source"
        is Input.Image -> "texture"
        is Input.Gradient -> if (input.radial) "radial" else "linear"
    }
    surfaceHint(Lang.Hollowengine.Gui.SceneUi.FILTER_MASK.lang)
    UiDropdown("mask-kind-$id", surfaceText(current), open, { open = it },
        listOf("mask_off", "mask_source", "linear", "radial", "texture").map { kind ->
            UiDropdownItem(surfaceText(kind), mark = UiMenuParts.radio(current == kind)) {
                if (kind == current) return@UiDropdownItem
                val next = when (kind) {
                    "mask_off" -> null
                    "mask_source" -> Input.SourceAlpha
                    "texture" -> Input.Image(TextureSource.Asset(""))
                    else -> Input.Gradient((input as? Input.Gradient)?.profile ?: UiFilterEffect.LinearMask(
                        90f, listOf(MaskStop(0f, 1f), MaskStop(1f, 0f))), kind == "radial")
                }
                set(next?.let { (mask ?: UiFilterMask()).copy(input = it) })
            }
        })
    if (mask == null) return
    when (input) {
        is Input.Gradient -> MaskGradientFields("mask-$id", input.profile, input.radial) {
            set(mask.copy(input = input.copy(profile = it)))
        }
        is Input.Image -> {
            TextureSourceField(state, node, "mask-$id", Lang.Hollowengine.Gui.SceneUi.TEXTURE.lang, input.source,
                extensions = EditorAssetRegistry.textureExtensions, field = "mask.input.source") { set(mask.copy(input = input.copy(source = it))) }
            var channels by remember(id) { mutableStateOf(false) }
            fun label(channel: MaskChannel) = surfaceText("mask_${channel.name.lowercase()}")
            UiDropdown("mask-channel-$id", label(input.channel), channels, { channels = it }, MaskChannel.entries.map { channel ->
                UiDropdownItem(label(channel), mark = UiMenuParts.radio(input.channel == channel)) {
                    set(mask.copy(input = input.copy(channel = channel)))
                }
            })
        }
        else -> Unit
    }
    Row(tags = listOf("insp-input-row")) {
        NumberField(mask.low.toDouble(), "mask-low-$id", Lang.Hollowengine.Gui.SceneUi.MASK_LOW.lang, min = 0.0, max = mask.high.toDouble(),
            step = 0.01, modifier = Modifier.size(0.px).grow()) { set(mask.copy(low = it.toFloat())) }
        NumberField(mask.high.toDouble(), "mask-high-$id", Lang.Hollowengine.Gui.SceneUi.MASK_HIGH.lang, min = mask.low.toDouble(), max = 1.0,
            step = 0.01, modifier = Modifier.size(0.px).grow()) { set(mask.copy(high = it.toFloat())) }
    }
    Row(tags = listOf("insp-input-row")) {
        Checkbox(mask.inverted, id = "mask-invert-$id", onCheckedChange = { set(mask.copy(inverted = it)) })
        Text(Lang.Hollowengine.Gui.SceneUi.MASK_INVERT.lang, tags = listOf("insp-label"), modifier = Modifier.grow()
            .input(clickable = true).onClick { set(mask.copy(inverted = !mask.inverted)) })
    }
}
