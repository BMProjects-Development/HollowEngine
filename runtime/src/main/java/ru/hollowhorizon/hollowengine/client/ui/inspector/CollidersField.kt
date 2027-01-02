package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.serialization.json.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.generated.Lang

/** Colliders on the bone whose attachment the inspector shows, by name, for [CollidersField]. */
val LocalEditorColliders = staticCompositionLocalOf { emptyList<String>() }

/**
 * Which of the bone's colliders something is made of, one box per collider.
 */
@Composable
internal fun CollidersField(label: String?, description: String?, value: JsonElement, onChange: (JsonElement) -> Unit) {
    val available = LocalEditorColliders.current
    val chosen = (value as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
    val takesAll = chosen.isEmpty()

    fun write(next: Set<String>) {
        if (next.isEmpty()) return
        val names = if (next.containsAll(available) && next.all { it in available }) emptyList() else next.toList()
        onChange(JsonArray(names.map(::JsonPrimitive)))
    }

    Column(tags = listOf("insp-field")) {
        FieldLabel(label, description)
        if (available.isEmpty()) {
            Text(Lang.Hollowengine.Gui.Inspector.Colliders.NONE_ON_BONE.lang, tags = listOf("insp-hint", "warning"))
            return@Column
        }
        val ticked = if (takesAll) available.toSet() else chosen.toSet()
        Text(
            if (takesAll) Lang.Hollowengine.Gui.Inspector.Colliders.ALL.lang else Lang.Hollowengine.Gui.Inspector.Colliders.SOME.lang(ticked.count { it in available }, available.size),
            tags = listOf("insp-hint"),
        )
        available.forEach { name ->
            key(name) { ColliderRow(name, name in ticked) { checked -> write(if (checked) ticked + name else ticked - name) } }
        }
        chosen.filterNot { it in available }.forEach { missing ->
            key(missing) { ColliderRow(Lang.Hollowengine.Gui.Inspector.Colliders.MISSING.lang(missing), true) { write(ticked - missing) } }
        }
    }
}

@Composable
private fun ColliderRow(label: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
    Row(
        tags = listOf("insp-check-row"),
        modifier = Modifier.input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND)
            .onClick { onToggle(!checked) },
    ) {
        Checkbox(checked = checked, onCheckedChange = onToggle, tags = listOf("insp-checkbox"))
        Text(label, tags = listOf("insp-check-label"), modifier = Modifier.grow(1f))
    }
}

