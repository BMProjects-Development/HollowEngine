package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.Button
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiButtonKind
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.generated.Lang

@Composable
internal fun HollowIdeHideToolbarDialog(
    visible: Boolean,
    onConfirm: (doNotShowAgain: Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    if (!visible) return

    var doNotShowAgain by remember { mutableStateOf(false) }
    Popup(
        anchorBounds = LocalUiViewport.current,
        alignment = UiPopupAlignment.Centered,
        id = "ide-hide-toolbar-dialog-popup",
        tags = listOf("dropdown-popup", "ide-hide-toolbar-dialog"),
        layer = 100,
        modal = true,
        onDismiss = onCancel,
    ) {
        Column(
            tags = listOf("ide-hide-toolbar-dialog-content"),
            modifier = Modifier.size(100.percent, UiLength.Fit)
                .maxSize(width = 300.px),
        ) {
            Text(
                Lang.Hollowengine.Gui.Ide.Popups.HIDE_TOOLBAR_TITLE.lang,
                tags = listOf("ide-hide-toolbar-dialog-title"),
            )
            Text(
                Lang.Hollowengine.Gui.Ide.Popups.HIDE_TOOLBAR_MESSAGE.lang,
                tags = listOf("ide-hide-toolbar-dialog-message"),
                modifier = Modifier.size(100.percent, UiLength.Fit).textWrap(),
            )
            Row(
                tags = listOf("ide-hide-toolbar-dialog-checkbox-row"),
                modifier = Modifier.alignItems(vertical = UiAlign.CENTER),
            ) {
                Checkbox(
                    checked = doNotShowAgain,
                    onCheckedChange = { doNotShowAgain = it },
                    id = "ide-hide-toolbar-dialog-checkbox",
                )
                Text(Lang.Hollowengine.Gui.Ide.Popups.DO_NOT_SHOW_AGAIN.lang)
            }
            Row(
                tags = listOf("ide-hide-toolbar-dialog-actions"),
                modifier = Modifier.size(100.percent, UiLength.Fit).alignItems(horizontal = UiAlign.END),
            ) {
                DialogButton(
                    id = "ide-hide-toolbar-dialog-cancel",
                    label = Lang.Hollowengine.Gui.Ide.Popups.CANCEL.lang,
                    onClick = onCancel,
                )
                DialogButton(
                    id = "ide-hide-toolbar-dialog-confirm",
                    label = Lang.Hollowengine.Gui.Ide.Popups.HIDE.lang,
                    primary = true,
                    onClick = { onConfirm(doNotShowAgain) },
                )
            }
        }
    }
}

@Composable
private fun DialogButton(id: String, label: String, primary: Boolean = false, onClick: () -> Unit) = Button(
    label,
    id = id,
    kind = if (primary) UiButtonKind.PRIMARY else UiButtonKind.NORMAL,
    tags = listOf("ide-hide-toolbar-dialog-button"),
    onClick = onClick,
)
