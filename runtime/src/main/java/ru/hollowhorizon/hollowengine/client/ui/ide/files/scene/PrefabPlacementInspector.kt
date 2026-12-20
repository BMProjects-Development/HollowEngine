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

private fun label(key: String) = "hollowengine.gui.prefab.$key".lang
private fun Enum<*>.title() = label(name.lowercase())

@Composable
private fun Picker(id: String, text: String, icon: String? = null, entries: () -> List<UiDropdownItem>) {
    var open by remember(id) { mutableStateOf(false) }
    UiDropdown(id, text, open, { open = it }, if (open) entries() else emptyList(), icon = icon)
}

@Composable
internal fun PrefabPlacementInspector(state: SceneEditorState) {
    val document = state.prefabDocument
    val prefab = document.prefab
    val owner = prefab.ownerType
    val root = document.root
    val conditions = prefab.conditions
    val requirements = remember(document.configurationRevision, root) {
        val subject = if (owner == PrefabOwner.SCENE) root.scene else root
        val members = subject.components.map { (id, value) ->
            ComponentPath.Member(value.javaClass, subject.componentEnabled(id), id, value as? SceneScope)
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
                    add("$verb · $types · ${condition.search.title()}")
                }
            }
        }
    }
    Section(label("applies"), id = "prefab-placement") {
        Picker("prefab-owner", owner.title()) {
            PrefabOwner.entries.map { type ->
                UiDropdownItem(type.title(), enabled = type != owner) {
                    if (document.setOwnerType(type, state.animations::linkedAnimations)) state.selectNode(null)
                }
            }
        }
        document.placementIssue?.let { Hint(it) }
        if (requirements.isNotEmpty()) {
            Hint(label("inferred"))
            for (requirement in requirements) Hint(requirement)
        }
        fun addComponent(rule: PrefabCondition?, submit: (PrefabCondition) -> Unit): List<UiDropdownItem> {
            val choices = ComponentRegistry.map { it.value }.filter {
                val onScene = owner == PrefabOwner.SCENE || rule?.search == ComponentSearch.SCENE
                (rule == null || it.id.toString() !in rule.components) &&
                    (rule == null && !onScene || it.rules.acceptsType(if (onScene) Scene::class else SceneObject::class)) &&
                    (rule?.search != ComponentSearch.SCOPE || SceneScope::class.java.isAssignableFrom(it.type.java))
            }
            return componentTypeItems(choices) { type ->
                val ids = rule?.components.orEmpty() + type.id.toString()
                val search = if (owner != PrefabOwner.SCENE && !type.rules.acceptsType(SceneObject::class)) ComponentSearch.SCENE else ComponentSearch.SELF
                submit(rule?.copy(components = ids) ?: PrefabCondition(ids, search))
            }
        }
        for ((index, rule) in conditions.withIndex()) key(index, rule) {
            val id = "prefab-condition-$index"
            fun change(next: PrefabCondition?) {
                document.setConditions(conditions.toMutableList().apply {
                    if (next == null) removeAt(index) else set(index, next)
                })
            }
            Box(tags = listOf("insp-divider"))
            Row(tags = listOf("insp-input-row")) {
                Picker("$id-kind", label(if (rule.excluded) "excluded" else "required")) {
                    listOf(false, true).map { excluded ->
                        UiDropdownItem(label(if (excluded) "excluded" else "required")) {
                            change(rule.copy(excluded = excluded))
                        }
                    }
                }
                if (rule.components.size > 1) Picker("$id-match", rule.match.title()) {
                    ComponentMatch.entries.map { match ->
                        UiDropdownItem(match.title()) { change(rule.copy(match = match)) }
                    }
                }
                InspectorIconButton(InspectorIcons.REMOVE, label("remove"), id = "$id-clear") { change(null) }
            }
            if (owner == PrefabOwner.OBJECT) Picker("$id-search", rule.search.title()) {
                ComponentSearch.entries.mapNotNull { search ->
                    val valid = rule.components.all { raw ->
                        val type = ResourceLocation.tryParse(raw)?.let { ComponentRegistry.ofOrNull(it) } ?: return@all true
                        when (search) {
                            ComponentSearch.SCENE -> type.rules.acceptsType(Scene::class)
                            ComponentSearch.SCOPE -> SceneScope::class.java.isAssignableFrom(type.type.java)
                            else -> type.rules.acceptsType(SceneObject::class)
                        }
                    }
                    if (!valid) null else UiDropdownItem(search.title()) { change(rule.copy(search = search)) }
                }
            }
            for (raw in rule.components) {
                val type = ResourceLocation.tryParse(raw)?.let { ComponentRegistry.ofOrNull(it) }
                val name = type?.let { ComponentLabels.componentName(it.id, it.codec.descriptor) } ?: raw
                Row(tags = listOf("insp-input-row")) {
                    Box(modifier = Modifier.size(0.px, UiLength.Fit).grow(1f)) { Hint(name) }
                    InspectorIconButton(InspectorIcons.REMOVE, name, id = "$id-$raw") {
                        val left = rule.components - raw
                        change(if (left.isEmpty()) null else rule.copy(components = left))
                    }
                }
            }
            Picker("$id-more", label("add_type"), PartIcons.ADD) { addComponent(rule, ::change) }
        }
        Picker("prefab-condition-add", label("add"), PartIcons.ADD) {
            addComponent(null) { document.setConditions(conditions + it) }
        }
    }
}
