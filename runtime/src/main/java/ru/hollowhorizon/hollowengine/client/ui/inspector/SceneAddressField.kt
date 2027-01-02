package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.*
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.hasModelArmature
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.api.schema.SchemaField
import ru.hollowhorizon.hollowengine.common.scene.Component
import java.util.UUID
import kotlin.reflect.KClass
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

/** The [ComponentOwner] whose component or attachment fields are currently being edited in the inspector. */
val LocalInspectorSceneOwner: ProvidableCompositionLocal<ComponentOwner?> = compositionLocalOf { null }

private object SceneNodeIcons {
    const val MODEL = Assets.Hollowengine.Textures.Gui.Icons.Files.RIG_ID
    const val BONE = Assets.Hollowengine.Textures.Gui.Icons.GRAPH_ID
    const val MESH = Assets.Hollowengine.Textures.Gui.Icons.BOX_ID
}

/** Delegated component references serialize as addresses but retain the property's target type. */
internal val SchemaField.componentTarget: KClass<*>?
    get() = (declaredType?.classifier as? KClass<*>)?.takeIf { Component::class.java.isAssignableFrom(it.java) }

private fun ComponentOwner.matchesTarget(type: KClass<*>?) =
    if (type == null) this is SceneObject else components.values.any { type.java.isAssignableFrom(it.componentClass) }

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

    internal data class ExternalGroup(
        val ownerId: UUID,
        val label: String,
        val options: List<Option>,
    )

    fun sceneRootOf(owner: SceneObject): SceneObject = generateSequence(owner) { it.parent }.last()

    fun collectOptions(owner: ComponentOwner, type: KClass<*>? = null): List<Option> = buildList {
        if ((owner as? SceneObject)?.spatialScope == null && owner.scene.matchesTarget(type)) {
            add(sceneOption(null, owner is Scene))
        }
        val roots = if (owner is SceneObject) listOf(sceneRootOf(owner)) else owner.scene.children
        for (root in roots) addAll(collectOptionsForRoot(root, null, owner, type))
    }

    private fun sceneOption(id: UUID?, self: Boolean): Option {
        val label = Lang.Hollowengine.Gui.Ide.Windows.SCENE.lang
        return Option(SceneAddress.scene(id), label, label, 0, SceneNodeIcons.MODEL, self)
    }

    fun collectExternalOptions(owner: ComponentOwner, type: KClass<*>? = null): List<ExternalGroup> {
        val hostEntity = owner.scene.extensionOrNull<Entity>() ?: return emptyList()
        val level = hostEntity.level() as? ClientLevel ?: return emptyList()
        return buildList {
            for (entity in level.entitiesForRendering()) {
                if (entity.isRemoved || entity === hostEntity) continue
                val root = AttachmentRegistry.attachmentsOrNull(entity)?.sceneObjectOrNull ?: continue
                if (root.isRemoved || root.scene.isClosed || root.scene === owner.scene) continue
                val options = buildList {
                    if ((owner as? SceneObject)?.spatialScope == null && root.scene.matchesTarget(type))
                        add(sceneOption(entity.uuid, false))
                    addAll(collectOptionsForRoot(root, entity.uuid, owner, type))
                }
                if (options.isEmpty()) continue
                val label = entity.displayName?.string?.takeIf { it.isNotBlank() } ?: root.name
                add(
                    ExternalGroup(
                        ownerId = entity.uuid,
                        label = label,
                        options = options,
                    ),
                )
            }
        }
    }

    private fun collectOptionsForRoot(
        root: SceneObject,
        ownerId: UUID?,
        selfNode: ComponentOwner,
        type: KClass<*>?,
    ): List<Option> {
        val result = ArrayList<Option>()
        fun walk(node: SceneObject, depth: Int, trail: List<String>) {
            if (selfNode is Scene && node.spatialScope != null) return
            val label = nodeLabel(node)
            val nextTrail = trail + label
            if (node.matchesTarget(type)) {
                val localAddress = if (ownerId == null) selfNode.addressOf(node) else root.targetAddressOf(node)
                val address = if (ownerId != null) localAddress.withOwner(ownerId) else localAddress
                result += Option(
                    address = address,
                    displayName = label,
                    pathLabel = nextTrail.joinToString(" / "),
                    depth = if (type == null) depth else 0,
                    icon = nodeIcon(node),
                    isSelf = node === selfNode,
                )
            }
            for (child in node.children) {
                walk(child, depth + 1, nextTrail)
            }
        }
        walk(root, 0, emptyList())
        return result
    }

    fun formatOwnerId(owner: ComponentOwner?, ownerId: UUID): String {
        val externalRoot = owner?.scene?.context?.resolveExternalScene(ownerId)
        val externalEntity = externalRoot?.scene?.extensionOrNull<Entity>()
        externalEntity?.displayName?.string?.takeIf { it.isNotBlank() }?.let { return it }
        externalRoot?.name?.takeIf { it.isNotBlank() }?.let { return it }
        return ownerId.toString().take(8)
    }

    fun formatDisplay(
        owner: ComponentOwner?,
        address: SceneAddress?,
        noneText: String = Lang.Hollowengine.Gui.Inspector.SceneNode.NONE.lang,
        selfSuffix: String = Lang.Hollowengine.Gui.Inspector.SceneNode.SELF.lang,
        missingSuffix: String = Lang.Hollowengine.Gui.Inspector.SceneNode.MISSING.lang,
        type: KClass<*>? = null,
    ): String {
        if (address == null) return noneText
        val ownerPrefix = address.owner?.let { "[${formatOwnerId(owner, it)}] " }.orEmpty()
        if (owner != null) {
            val resolved = owner.resolveOwner(address)
            if (resolved is Scene && resolved.matchesTarget(type)) return ownerPrefix + Lang.Hollowengine.Gui.Ide.Windows.SCENE.lang
            if (resolved is SceneObject && resolved.matchesTarget(type)) {
                val pathText = generateSequence(resolved) { it.parent }.toList().asReversed()
                    .joinToString(" / ", transform = ::nodeLabel)
                return if (resolved === owner) "$ownerPrefix$pathText ($selfSuffix)" else "$ownerPrefix$pathText"
            }
        }
        val raw = when {
            address.path.isNotEmpty() -> address.path.joinToString("/")
            address.relative -> selfSuffix
            else -> noneText
        }
        return if (owner != null) "$ownerPrefix$raw ($missingSuffix)" else "$ownerPrefix$raw"
    }

    private fun nodeLabel(node: SceneObject): String = if (node.modelSource != null) node.poseName else node.name

    private fun nodeIcon(node: SceneObject): String {
        if (node.modelSource != null) {
            val hasMesh =
                (node.modelSource as? NodeDefinition)?.mesh != null || node.components.values.any { Mesh::class.java.isAssignableFrom(it.componentClass) }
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
    type: KClass<*>? = null,
    allowExternal: Boolean = true,
    onChange: (SceneAddress?) -> Unit,
) {
    val owner = LocalInspectorSceneOwner.current
    var open by remember(id) { mutableStateOf(false) }
    var anchor by remember(id) { mutableStateOf(UiRect.Zero) }
    val display = SceneAddressPicker.formatDisplay(owner, value, type = type)
    val isMissing = value != null && owner != null && owner.resolveOwner(value)?.matchesTarget(type) != true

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
            type = type,
            selected = value,
            allowExternal = allowExternal,
            nullable = nullable,
            onDismiss = { open = false },
        ) { picked ->
            open = false
            onChange(picked)
        }
    }
}

private enum class AddressPickScope { LOCAL, EXTERNAL }

@Composable
private fun SceneAddressPopup(
    anchor: UiRect,
    id: String,
    owner: ComponentOwner?,
    type: KClass<*>?,
    selected: SceneAddress?,
    allowExternal: Boolean,
    nullable: Boolean,
    onDismiss: () -> Unit,
    onPick: (SceneAddress?) -> Unit,
) {
    val canPickExternal = allowExternal && (owner?.scene?.extensionOrNull<Entity>() != null || selected?.isExternal == true)
    var scope by remember(id) {
        mutableStateOf(
            if (selected?.isExternal == true && canPickExternal) AddressPickScope.EXTERNAL else AddressPickScope.LOCAL,
        )
    }
    var query by remember(id) { mutableStateOf("") }
    val sceneChanges = owner?.scene?.onChanged.observe { it !is SceneChangedEvent.Transform }
    val options = remember(owner, sceneChanges, type) {
        owner?.let { SceneAddressPicker.collectOptions(it, type) }.orEmpty()
    }
    val externalGroups = remember(owner, sceneChanges, scope, type) {
        if (scope == AddressPickScope.EXTERNAL && owner != null) {
            SceneAddressPicker.collectExternalOptions(owner, type)
        } else {
            emptyList()
        }
    }
    val matches = remember(options, query) {
        if (query.isBlank()) options
        else options.filter {
            it.displayName.contains(query, ignoreCase = true) || it.pathLabel.contains(query, ignoreCase = true)
        }
    }
    val externalMatches = remember(externalGroups, query) {
        if (query.isBlank()) externalGroups
        else externalGroups.mapNotNull { group ->
            val groupMatch = group.label.contains(query, ignoreCase = true)
            val matchingOpts = if (groupMatch) group.options else group.options.filter {
                it.displayName.contains(query, ignoreCase = true) || it.pathLabel.contains(query, ignoreCase = true)
            }
            if (matchingOpts.isEmpty()) null else group.copy(options = matchingOpts)
        }
    }
    val selectedNode = remember(owner, selected, sceneChanges) { selected?.let { owner?.resolveOwner(it) } }
    val selectedAddress = remember(owner, selectedNode, selected) {
        if (owner != null && selectedNode != null && selected?.isExternal != true) {
            owner.addressOf(selectedNode)
        } else {
            selected
        }
    }
    val selfText = Lang.Hollowengine.Gui.Inspector.SceneNode.SELF.lang

    Popup(
        anchorBounds = anchor,
        id = "$id-popup",
        tags = listOf("dropdown-popup", "insp-bone-popup"),
        onDismiss = onDismiss,
    ) {
        if (owner != null && canPickExternal) {
            Pills(
                values = AddressPickScope.entries,
                current = scope,
                label = {
                    when (it) {
                        AddressPickScope.LOCAL -> Lang.Hollowengine.Gui.Inspector.SceneNode.SCOPE_LOCAL.lang
                        AddressPickScope.EXTERNAL -> Lang.Hollowengine.Gui.Inspector.SceneNode.SCOPE_EXTERNAL.lang
                    }
                },
            ) { scope = it }
        }

        TextField(
            value = query,
            id = "$id-search",
            placeholder = Lang.Hollowengine.Gui.Inspector.SceneNode.SEARCH.lang,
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
                    label = Lang.Hollowengine.Gui.Inspector.SceneNode.CLEAR.lang,
                    icon = null,
                    depth = 0,
                    selected = false,
                ) { onPick(null) }
            }
            when {
                owner == null -> Text(Lang.Hollowengine.Gui.Inspector.SceneNode.NO_SCENE.lang, tags = listOf("insp-hint"))
                scope == AddressPickScope.LOCAL -> {
                    if (matches.isEmpty()) {
                        Text(Lang.Hollowengine.Gui.Inspector.SceneNode.NO_MATCHES.lang, tags = listOf("insp-hint"))
                    } else {
                        matches.forEachIndexed { index, option ->
                            key("local-$index-${option.address}") {
                                val rowText = buildString {
                                    append(if (query.isBlank() && type == null) option.displayName else option.pathLabel)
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

                externalMatches.isEmpty() -> {
                    val emptyKey = if (externalGroups.isEmpty()) "no_external" else "no_matches"
                    Text(sceneNodeText(emptyKey), tags = listOf("insp-hint"))
                }

                else -> {
                    externalMatches.forEachIndexed { groupIndex, group ->
                        key("ext-group-$groupIndex-${group.ownerId}") {
                            Text(group.label, tags = listOf("insp-hint"))
                            group.options.forEachIndexed { index, option ->
                                key("ext-$groupIndex-$index-${option.address}") {
                                    val rowText =
                                        if (query.isBlank() && type == null) option.displayName else option.pathLabel
                                    SceneAddressRow(
                                        id = "$id-ext-$groupIndex-$index",
                                        label = rowText,
                                        icon = option.icon,
                                        depth = if (query.isBlank()) option.depth else 0,
                                        selected = selected == option.address,
                                    ) { onPick(option.address) }
                                }
                            }
                        }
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
