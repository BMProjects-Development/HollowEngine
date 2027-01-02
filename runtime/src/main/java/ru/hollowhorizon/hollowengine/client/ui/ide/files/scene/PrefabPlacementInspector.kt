package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.PartIcons
import ru.hollowhorizon.hollowengine.client.ui.ide.componentTypeItems
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.generated.Lang

private fun label(key: String) = "hollowengine.gui.prefab.$key".lang
private fun Enum<*>.title() = label(name.lowercase())

@Composable
private fun Picker(id: String, text: String, icon: String? = null, entries: () -> List<UiDropdownItem>) {
    var open by remember(id) { mutableStateOf(false) }
    UiDropdown(id, text, open, { open = it }, if (open) entries() else emptyList(), icon = icon, tags = listOf("placement-picker"))
}

@Composable
internal fun PrefabPlacementInspector(state: SceneEditorState) {
    val document = state.prefabDocument
    val prefab = document.prefab
    val owner = prefab.ownerType
    val root = document.root
    val conditions = prefab.conditions
    val requirements = remember(document.configurationRevision, root, owner) {
        val subject = if (owner == PrefabOwner.SCENE) root.scene else root
        val members = subject.components.map { (id, value) ->
            ComponentPath.Member(value.componentClass, subject.componentEnabled(id), id, value as? SceneScope)
        }
        val path = ComponentPath(root.scene, null, members)
        buildSet {
            for (member in members) {
                val rules = ComponentRules.of(member.type)
                for (extension in rules.extensions) add(extension.java.simpleName)
                for (condition in rules.conditions) {
                    if (!condition.excluded && path.matches(condition, member)) continue
                    val verb = label(if (condition.excluded) "excluded" else "required")
                    val types = condition.components.joinToString { it.java.simpleName }
                    add("[$verb] $types: ${condition.search.title()}")
                }
            }
        }
    }
    Section(Lang.Hollowengine.Gui.Prefab.APPLIES.lang, id = "prefab-placement") {
        Picker("prefab-owner", owner.title()) {
            PrefabOwner.entries.map { type ->
                UiDropdownItem(type.title(), enabled = type != owner) {
                    if (document.setOwnerType(type, state.animations::linkedAnimations)) state.selectNode(null)
                }
            }
        }
        document.placementIssue?.let { Hint(it) }
        if (requirements.isNotEmpty()) {
            Section(Lang.Hollowengine.Gui.Prefab.INFERRED.lang, boxed = true) {
                for (requirement in requirements) Hint(requirement)
            }
        }
    }
    Section(Lang.Hollowengine.Gui.Prefab.CONDITIONS.lang, id = "prefab-conditions", help = Lang.Hollowengine.Gui.Prefab.Conditions.HINT.lang) {
        var draft by remember(document, owner) { mutableStateOf<PrefabCondition?>(null) }
        for ((index, rule) in conditions.withIndex()) key(rule) {
            ConditionCard("prefab-condition-$index", owner, rule, conditions - rule, draft = false) { next ->
                if (document.prefab.conditions != conditions) return@ConditionCard
                document.setConditions(conditions.toMutableList().apply {
                    if (next == null) removeAt(index) else set(index, next)
                })
            }
        }
        val pending = draft
        if (pending == null) {
            Button(Lang.Hollowengine.Gui.Prefab.ADD.lang, id = "prefab-condition-add", icon = PartIcons.ADD, tags = listOf("placement-add")) {
                draft = PrefabCondition(emptyList())
            }
        } else {
            ConditionCard("prefab-condition-new", owner, pending, conditions, draft = true) { next ->
                if (next == null || next.components.isEmpty()) draft = next
                else if (document.setConditions(document.prefab.conditions + next)) draft = null
            }
        }
    }
}

private fun String.componentType() = ResourceLocation.tryParse(this)?.let { ComponentRegistry.ofOrNull(it) }

private fun ComponentType<*>.availableAt(search: ComponentSearch, owner: PrefabOwner): Boolean = when {
    owner == PrefabOwner.SCENE || search == ComponentSearch.SCENE -> rules.acceptsType(Scene::class)
    search == ComponentSearch.SCOPE -> SceneScope::class.java.isAssignableFrom(type.java)
    else -> rules.acceptsType(SceneObject::class)
}

@Composable
private fun ConditionCard(
    id: String, owner: PrefabOwner, rule: PrefabCondition, others: List<PrefabCondition>,
    draft: Boolean, change: (PrefabCondition?) -> Unit,
) {
    fun unique(next: PrefabCondition) = others.none(next::equivalentTo)

    fun option(title: String, next: PrefabCondition) =
        UiDropdownItem(title, enabled = rule != next && unique(next)) { change(next) }

    fun choices(replace: String? = null): List<UiDropdownItem> {
        fun candidate(type: ComponentType<*>): PrefabCondition {
            val name = type.id.toString()
            val names = if (replace == null) rule.components + name
                else rule.components.map { if (it == replace) name else it }
            return rule.copy(components = names)
        }
        val available = ComponentRegistry.map { it.value }.filter {
            it.availableAt(rule.search, owner) && it.id.toString() !in rule.components && unique(candidate(it))
        }
        return componentTypeItems(available) { change(candidate(it)) }
    }

    Column(id = id, tags = listOf("placement-condition")) {
        Row(tags = listOf("insp-input-row")) {
            Box(modifier = Modifier.size(0.px, UiLength.Fit).grow(1f)) {
                Picker("$id-kind", label(if (rule.excluded) "excluded" else "required")) {
                    listOf(option(Lang.Hollowengine.Gui.Prefab.REQUIRED.lang, rule.copy(excluded = false)),
                        option(Lang.Hollowengine.Gui.Prefab.EXCLUDED.lang, rule.copy(excluded = true)))
                }
            }
            if (rule.components.size > 1) Box(modifier = Modifier.size(0.px, UiLength.Fit).grow(1f)) {
                Picker("$id-match", rule.match.title()) {
                    ComponentMatch.entries.map { option(it.title(), rule.copy(match = it)) }
                }
            }
            val action = if (draft) InspectorIcons.CLOSE else InspectorIcons.REMOVE
            InspectorIconButton(action, label(if (draft) "cancel" else "remove"), id = "$id-clear") { change(null) }
        }
        if (owner == PrefabOwner.OBJECT) Row(tags = listOf("insp-input-row")) {
            Text(Lang.Hollowengine.Gui.Prefab.WHERE.lang, tags = listOf("placement-where"))
            Box(modifier = Modifier.size(0.px, UiLength.Fit).grow(1f)) {
                Picker("$id-search", rule.search.title()) {
                    ComponentSearch.entries.filter { search ->
                        rule.components.all { it.componentType()?.availableAt(search, owner) != false }
                    }.map { option(it.title(), rule.copy(search = it)) }
                }
            }
        }
        Box(tags = listOf("insp-divider"))
        for (raw in rule.components) key(raw) {
            val type = raw.componentType()
            val name = type?.let { ComponentLabels.componentName(it.id, it.codec.descriptor) } ?: raw
            val icon = type?.let { ComponentLabels.componentIcon(it.codec.descriptor) } ?: PartIcons.ATTACHMENT
            Row(tags = listOf("insp-input-row", "placement-member")) {
                Box(modifier = Modifier.size(0.px, UiLength.Fit).grow(1f)) {
                    Picker("$id-type-$raw", name, icon) { choices(raw) }
                }
                if (rule.components.size > 1) {
                    val remaining = rule.copy(components = rule.components - raw)
                    InspectorIconButton(InspectorIcons.CLOSE, Lang.Hollowengine.Gui.Prefab.REMOVE_TYPE.lang(name), id = "$id-remove-$raw") {
                        change(remaining.takeIf(::unique))
                    }
                }
            }
        }
        Picker("$id-more", label(if (draft) "select" else "add_type"), PartIcons.ADD) { choices() }
    }
}
