package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.events.eventListenerOf
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.hasModelArmature
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject

/** The [SceneObject] whose component or attachment fields are currently being edited in the inspector. */
val LocalInspectorSceneOwner: ProvidableCompositionLocal<SceneObject?> = compositionLocalOf { null }

private object SceneNodeIcons {
    const val MODEL = "hollowengine:textures/gui/icons/files/rig.svg"
    const val BONE = "hollowengine:textures/gui/icons/graph.svg"
    const val MESH = "hollowengine:textures/gui/icons/box.svg"
}

/** Pure scene tree option collection and readable path formatting for [SceneAddressField]. */
internal object SceneAddressPicker {
    internal data class Option(
        val address: SceneAddress,
        val displayName: String,
        val pathLabel: String,
        val depth: Int,
        val icon: String,
        val isSelf: Boolean,
    )

    fun sceneRootOf(owner: SceneObject): SceneObject = generateSequence(owner) { it.parent }.last()

    fun collectOptions(owner: SceneObject): List<Option> {
        val root = sceneRootOf(owner)
        val result = ArrayList<Option>()
        fun walk(node: SceneObject, depth: Int, trail: List<String>) {
            val label = nodeLabel(node)
            val nextTrail = trail + label
            result += Option(
                address = owner.targetAddressOf(node),
                displayName = label,
                pathLabel = nextTrail.joinToString(" / "),
                depth = depth,
                icon = nodeIcon(node),
                isSelf = node === owner,
            )
            for (child in node.children) {
                walk(child, depth + 1, nextTrail)
            }
        }
        walk(root, 0, emptyList())
        return result
    }

    fun formatDisplay(
        owner: SceneObject?,
        address: SceneAddress?,
        noneText: String = sceneNodeText("none"),
        selfSuffix: String = sceneNodeText("self"),
        missingSuffix: String = sceneNodeText("missing"),
    ): String {
        if (address == null) return noneText
        if (owner != null) {
            val resolved = owner.resolveAddress(address)
            if (resolved != null) {
                val pathText = generateSequence(resolved) { it.parent }.toList().asReversed()
                    .joinToString(" / ", transform = ::nodeLabel)
                return if (resolved === owner) "$pathText ($selfSuffix)" else pathText
            }
        }
        val raw = when {
            address.importedPath.isNotEmpty() -> address.importedPath.joinToString("/") {
                if (it.occurrence == 1) it.name else "${it.name}#${it.occurrence}"
            }

            address.instanceId == SceneAddress.SELF -> selfSuffix
            else -> address.instanceId.toString().take(8)
        }
        return if (owner != null) "$raw ($missingSuffix)" else raw
    }

    private fun nodeLabel(node: SceneObject): String = if (node.modelSource != null) node.poseName else node.name

    private fun nodeIcon(node: SceneObject): String {
        if (node.modelSource != null) {
            val hasMesh =
                (node.modelSource as? NodeDefinition)?.mesh != null || node.components.values.any { it is Mesh }
            return if (hasMesh) SceneNodeIcons.MESH else SceneNodeIcons.BONE
        }
        return if (node.hasModelArmature()) SceneNodeIcons.MODEL else SceneNodeIcons.BONE
    }
}

@Composable
internal fun SceneAddressField(
    label: String?,
    description: String?,
    value: SceneAddress?,
    nullable: Boolean,
    id: String,
    onChange: (SceneAddress?) -> Unit,
) {
    val owner = LocalInspectorSceneOwner.current
    var open by remember(id) { mutableStateOf(false) }
    var anchor by remember(id) { mutableStateOf(UiRect.Zero) }
    val display = SceneAddressPicker.formatDisplay(owner, value)
    val isMissing = value != null && owner != null && owner.resolveAddress(value) == null

    Column(tags = listOf("insp-field")) {
        FieldLabel(label, description)
        Row(
            id = "$id-trigger",
            tags = listOfNotNull("insp-bone", if (value == null) "empty" else "set", "missing".takeIf { isMissing }),
            modifier = Modifier.size(100.percent, 22.px).input(hoverable = true, clickable = true)
                .cursor(UiCursorShape.HAND).alignItems(vertical = UiAlign.CENTER).onPlaced { anchor = it }
                .onClick { event ->
                    open = !open
                    event.consume()
                },
        ) {
            Text(
                display,
                tags = listOf("insp-bone-label"),
                modifier = Modifier.size(0.px, UiLength.Fit).grow(1f),
            )
            Box(tags = listOf("dropdown-button-arrow"))
        }
    }

    if (open) {
        SceneAddressPopup(
            anchor = anchor,
            id = id,
            owner = owner,
            selected = value,
            nullable = nullable,
            onDismiss = { open = false },
        ) { picked ->
            open = false
            onChange(picked)
        }
    }
}

@Composable
private fun SceneAddressPopup(
    anchor: UiRect,
    id: String,
    owner: SceneObject?,
    selected: SceneAddress?,
    nullable: Boolean,
    onDismiss: () -> Unit,
    onPick: (SceneAddress?) -> Unit,
) {
    var query by remember(id) { mutableStateOf("") }
    var sceneChanges by remember(owner?.scene) { mutableIntStateOf(0) }
    DisposableEffect(owner?.scene) {
        val scene = owner?.scene
        val listener = scene?.onChanged?.register(eventListenerOf { sceneChanges++ })
        onDispose { if (scene != null && listener != null) scene.onChanged.unregister(listener) }
    }
    val options = remember(owner, sceneChanges) {
        owner?.let(SceneAddressPicker::collectOptions).orEmpty()
    }
    val matches = remember(options, query) {
        if (query.isBlank()) options
        else options.filter {
            it.displayName.contains(query, ignoreCase = true) || it.pathLabel.contains(query, ignoreCase = true)
        }
    }
    val selectedNode = remember(owner, selected) { selected?.let { owner?.resolveAddress(it) } }
    val selectedAddress = remember(owner, selectedNode) {
        if (owner != null && selectedNode != null) owner.targetAddressOf(selectedNode) else selected
    }
    val selfText = sceneNodeText("self")

    Popup(
        anchorBounds = anchor,
        id = "$id-popup",
        tags = listOf("dropdown-popup", "insp-bone-popup"),
        onDismiss = onDismiss,
    ) {
        TextField(
            value = query,
            id = "$id-search",
            placeholder = sceneNodeText("search"),
            fontSize = 9f,
            onChange = { query = it },
            tags = listOf("insp-input"),
            modifier = Modifier.size(100.percent, 22.px),
        )

        Column(
            tags = listOf("insp-bone-list"),
            modifier = Modifier.scrollable(horizontal = false),
        ) {
            if (nullable && selected != null) {
                SceneAddressRow(
                    id = "$id-clear",
                    label = sceneNodeText("clear"),
                    icon = null,
                    depth = 0,
                    selected = false,
                ) { onPick(null) }
            }
            when {
                owner == null -> Text(sceneNodeText("no_scene"), tags = listOf("insp-hint"))
                matches.isEmpty() -> Text(sceneNodeText("no_matches"), tags = listOf("insp-hint"))
                else -> matches.forEachIndexed { index, option ->
                    key("$index-${option.address}") {
                        val rowText = buildString {
                            append(if (query.isBlank()) option.displayName else option.pathLabel)
                            if (option.isSelf) append(" ($selfText)")
                        }
                        SceneAddressRow(
                            id = "$id-opt-$index",
                            label = rowText,
                            icon = option.icon,
                            depth = if (query.isBlank()) option.depth else 0,
                            selected = selectedAddress == option.address,
                        ) { onPick(option.address) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SceneAddressRow(
    id: String,
    label: String,
    icon: String?,
    depth: Int,
    selected: Boolean,
    onPick: () -> Unit,
) {
    Row(
        id = id,
        tags = if (selected) listOf("dropdown-item", "selected") else listOf("dropdown-item"),
        modifier = Modifier.input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND)
            .alignItems(vertical = UiAlign.CENTER).padding((6 + depth * 10).px, 0.px, 6.px, 0.px).onClick { event ->
                onPick()
                event.consume()
            },
    ) {
        if (icon != null) {
            Image(icon, modifier = Modifier.size(11.px, 11.px).padding(0.px, 0.px, 4.px, 0.px))
        }
        Text(label, tags = listOf("dropdown-item-label"))
    }
}

private fun sceneNodeText(name: String): String = "hollowengine.gui.inspector.scene_node.$name".lang
