package ru.hollowhorizon.hollowengine.client.ui.widgets

import androidx.compose.runtime.Composable
import net.minecraft.client.Minecraft
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.utils.IconHelper
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scripting.ide.DefinitionLocation
import ru.hollowhorizon.hollowengine.common.scripting.ide.HoverOrigin

@Composable
internal fun HoverSourceFooter(
    origin: HoverOrigin,
    signature: String,
    navigate: ((DefinitionLocation) -> Unit)?,
) {
    val target = origin.definition
    val canOpen = target != null && navigate != null
    val open = { if (target != null && navigate != null) navigate(target) }
    Column(tags = listOf("ide-hover-source"), modifier = Modifier.size(100.percent)) {
        origin.packageName?.let { name ->
            Row(tags = listOf("ide-hover-origin-row"), modifier = Modifier.size(100.percent)) {
                Image("hollowengine:textures/gui/icons/autocomplete_package.svg", tags = listOf("ide-hover-origin-icon"))
                Text(name, tags = listOf("ide-hover-package"), modifier = Modifier.grow().textWrap(true))
            }
        }
        Row(tags = listOf("ide-hover-origin-row"), modifier = Modifier.size(100.percent)) {
            Column(tags = listOf("ide-hover-files"), modifier = Modifier.grow().minSize(0.px)) {
                Row(
                    id = "ide-hover-file",
                    tags = listOfNotNull("ide-hover-origin-row", "ide-hover-file-link".takeIf { canOpen }),
                    modifier = if (!canOpen) Modifier.size(100.percent) else Modifier.size(100.percent)
                        .input(hoverable = true, clickable = true)
                        .cursor(UiCursorShape.HAND).onClick { event ->
                            if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                                open()
                                event.consume()
                            }
                        },
                ) {
                    Image(IconHelper.forFile(origin.fileName).toString(), tags = listOf("ide-hover-origin-icon"))
                    Text(origin.fileName, tags = listOf("ide-hover-file"), modifier = Modifier.grow().textWrap(true))
                }
                (origin.module ?: origin.library)?.let { label ->
                    Row(
                        id = "ide-hover-library",
                        tags = listOf("ide-hover-origin-row"),
                        modifier = Modifier.size(100.percent).tooltipOnHover(origin.library.orEmpty()),
                    ) {
                        val icon = if (origin.module != null) "vfx/modules" else "files/archive"
                        Image("hollowengine:textures/gui/icons/$icon.svg", tags = listOf("ide-hover-origin-icon"))
                        Text(label, tags = listOf("ide-hover-library"), modifier = Modifier.grow().minSize(0.px))
                    }
                }
            }
            Row(tags = listOf("ide-hover-actions")) {
                if (canOpen) IconButton(
                    "hollowengine:textures/gui/icons/export.svg",
                    "hollowengine.gui.keymap.action.code.definition".lang,
                    id = "ide-hover-open-source",
                    onClick = open,
                )
                IconButton(
                    "hollowengine:textures/gui/icons/copy.svg",
                    "hollowengine.gui.ide.editor.hover.copy_signature".lang,
                    id = "ide-hover-copy-signature",
                ) { Minecraft.getInstance().keyboardHandler.clipboard = signature }
            }
        }
    }
}
