package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimationDeclarations
import ru.hollowhorizon.hollowengine.client.shadergraph.modelParameters
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.componentLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animator.ExpressionField
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.editorValues
import ru.hollowhorizon.hollowengine.client.ui.widgets.ExpressionEditing
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdown
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.vfx.*
import ru.hollowhorizon.hollowengine.generated.Lang

internal fun driverText(key: String) = "hollowengine.gui.drivers.$key".lang

internal fun Any.driverOutput(): DriverProperty? = when (this) {
    is Driver -> output
    is ComponentConfig if isType<Driver>() -> this[Driver::output.name] as? DriverProperty
    else -> null
}

internal fun defaultDriverProperty(owner: ComponentOwner?) =
    emptyProperty(owner?.addressOf(owner) ?: SceneAddress.self())

private fun emptyProperty(address: SceneAddress) = DriverProperty(DriverTarget(address))

internal object DriverField : InspectorComponentWidget {
    override val siblings = setOf(Driver::expression.name, Driver::inputs.name)

    @Composable
    override fun Content(field: InspectorWidgetField) {
        val format = ComponentJson.format
        val output = format.decodeFromJsonElement(DriverProperty.serializer(), field.value)
        PropertyChoice(field.path, output) { field.onChange(format.encodeToJsonElement(DriverProperty.serializer(), it)) }
    }

    @Composable
    override fun Content(field: InspectorComponentField) {
        val config = field.config
        val id = field.componentPath
        val owner = LocalInspectorSceneOwner.current
        val output = config.driverOutput()?.takeUnless { it == DriverProperty() } ?: defaultDriverProperty(owner)
        val inputs = (config[Driver::inputs.name] as? List<*>)?.filterIsInstance<DriverInput>().orEmpty()
        val expression = config[Driver::expression.name] as? String ?: ""
        fun setInputs(next: List<DriverInput>) = field.onChange(config.with(Driver::inputs, next))
        val names = inputs.map { it.name }.filter(inputs::validInputName).toSet()
        val editing = remember(names) { ExpressionEditing(driverLanguage(names)) }
        Column(tags = listOf("driver-output")) {
            Label(Lang.Hollowengine.Gui.Drivers.OUTPUT.lang)
            PropertyChoice("$id-output", output) { field.onChange(config.with(Driver::output, it)) }
        }
        if (output.property.isNotBlank() && (inputs.any { it.source == output } ||
            owner?.components?.any { (key, value) -> key != field.componentId && value.driverOutput() == output &&
                    owner.componentEnabled(key) } == true)) {
            Hint(Lang.Hollowengine.Gui.Drivers.CYCLE.lang)
        }
        ExpressionField(Lang.Hollowengine.Gui.Drivers.EXPRESSION.lang, expression, "$id-expression", help = Lang.Hollowengine.Gui.Drivers.HINT.lang, editing = editing) {
            field.onChange(config.with(Driver::expression, it))
        }
        var expanded by remember(id) { mutableStateOf(inputs.isNotEmpty()) }
        fun add() {
            val name = generateSequence(1) { it + 1 }.map { "value$it" }.first { name -> inputs.none { it.name == name } }
            expanded = true
            setInputs(inputs + DriverInput(name, emptyProperty(output.target.node)))
        }
        CollapsibleSection(Lang.Hollowengine.Gui.Drivers.INPUTS.lang, expanded, "$id-inputs", icon = InspectorIcons.DRIVER, trailing = {
            Text(inputs.size.toString(), tags = listOf("driver-count"))
            InspectorIconButton(InspectorIcons.ADD, Lang.Hollowengine.Gui.Drivers.ADD_INPUT.lang, id = "$id-add-input", onClick = ::add)
        }, onToggle = { expanded = !expanded }) {
            if (inputs.isEmpty()) {
                InspectorButton(Lang.Hollowengine.Gui.Drivers.ADD_INPUT.lang, InspectorIcons.ADD, id = "$id-first-input", onClick = ::add)
            }
            inputs.forEachIndexed { index, input ->
                val key = "$id-input-$index"
                fun edit(next: DriverInput) = setInputs(inputs.toMutableList().apply { set(index, next) })
                Column(id = key, tags = listOf("driver-input")) {
                    TextRow(Lang.Hollowengine.Gui.Drivers.NAME.lang, input.name, id = "$key-name", trailing = {
                        InspectorIconButton(InspectorIcons.REMOVE, Lang.Hollowengine.Gui.Drivers.REMOVE_INPUT.lang, id = "$key-remove") {
                            setInputs(inputs.toMutableList().apply { removeAt(index) })
                        }
                    }) { edit(input.copy(name = it)) }
                    if (input.name !in names) Hint(Lang.Hollowengine.Gui.Drivers.INVALID.lang)
                    else if (input.name == "input" || AnimationDeclarations.root(input.name) != null ||
                        AnimationDeclarations.fieldOnReceivers(input.name) != null) {
                        Hint(Lang.Hollowengine.Gui.Drivers.QUALIFIED.lang.format(input.name))
                    }
                    PropertyChoice(key, input.source) { edit(input.copy(source = it)) }
                }
            }
        }
    }
}

private data class Choice(val property: DriverProperty, val label: String, val axes: List<String>) {
    fun matches(value: DriverProperty) = property.target == value.target && property.property == value.property
}

private fun DriverTransform.title() = "hollowengine.gui.vfx.${name.lowercase()}".lang

internal fun DriverProperty.label(owner: ComponentOwner?): String {
    if (property.isBlank()) return Lang.Hollowengine.Gui.Drivers.OUTPUT.lang
    val node = owner?.resolveOwner(target.node)
    val part = if (target.id == null) DriverTransform.entries.find { it.name == property } else null
    val component = target.id?.let { node?.component(it) }
    val field = component?.let { ComponentFields.animatable(it).find { f -> f.name == property } }
    val axis = when {
        part != null -> "XYZ".getOrNull(channel)
        field?.kind == ComponentFields.Kind.COLOR -> "RGBA".getOrNull(channel)
        field?.kind == ComponentFields.Kind.VECTOR -> "XYZW".getOrNull(channel)
        else -> null
    }
    val label = part?.title() ?: field?.displayName(component.driverLabels()) ?: property.substringAfterLast('.')
    val targetName = (node as? SceneObject)?.name?.takeIf { node !== owner }
    val channelLabel = label + (axis?.let { " $it" } ?: "")
    return if (targetName.isNullOrBlank()) channelLabel else "$channelLabel ($targetName)"
}

private fun Any.driverLabels(): Map<String, String> {
    val material = when (this) {
        is VfxRibbonSpec -> material
        is ComponentConfig if isType<VfxRibbonSpec>() -> this[VfxRibbonSpec::material.name] as? MaterialSpec
        else -> materialSpecOrNull()
    }
    val layers = meshLayers()
    if (material == null && layers.isEmpty()) return emptyMap()
    val prefix = when {
        hasComponentType<Mesh>() || hasComponentType<Decal>() -> "material.material"
        hasComponentType<LightSource>() -> "volume.material.material"
        else -> "material"
    }
    return buildMap {
        fun include(spec: MaterialSpec, path: String, label: String = "") {
            val values = spec.editorValues()
            for (parameter in ShaderMaterials.modelParameters(spec.graph, null)) {
                val key = values.parameterPath(path, parameter)
                put(key, label + parameter.title)
                values.vectors[parameter.name]?.indices?.forEach { index ->
                    put("$key.$index", label + parameter.title + " " + ("XYZW".getOrNull(index) ?: index))
                }
            }
        }
        if (material != null) include(material, prefix)
        for ((index, layer) in layers.withIndex()) {
            if (layer !is MaterialRef.Inline) continue
            include(layer.material, "layers.$index.material", Lang.Hollowengine.Gui.SceneMesh.LAYER.lang(index + 1) + " / ")
        }
    }
}

private fun ComponentFields.Field.displayName(labels: Map<String, String>) =
    labels[name] ?: when (name) {
        "particle.rotation" -> Lang.Hollowengine.Gui.Vfx.SPIN.lang
        VfxRibbonSpec::lengthColor.name -> Lang.Hollowengine.Gui.Vfx.LENGTH_COLOR.lang
        else -> name.substringAfterLast('.')
    }

private fun componentChoices(node: ComponentOwner, address: SceneAddress): Map<String, List<Choice>> {
    val components = node.components
    val labels = components.mapValues { componentLabel(it.value, node) }
    val duplicates = labels.values.groupingBy { it }.eachCount()
    val emitted = (node as? SceneObject)?.isTemplate == true
    return buildMap {
        for ((key, component) in components) {
            val label = labels.getValue(key)
            val group = if (duplicates[label] == 1) label else "$label (${key.toString().take(8)})"
            val fields = ComponentFields.animatable(component)
            val titles = component.driverLabels()
            val counts = fields.groupingBy { it.displayName(titles) }.eachCount()
            val choices = fields.mapNotNull { field ->
                if (field.kind == ComponentFields.Kind.DISCRETE) return@mapNotNull null
                if (component.hasComponentType<VfxParticleRendererSpec>() && field.name.startsWith("particle.")) {
                    if (component.hasComponentType<VfxTrailSpec>() && !field.name.startsWith("particle.color")) return@mapNotNull null
                    if (!emitted) return@mapNotNull null
                }
                val axisNames = if (field.kind == ComponentFields.Kind.COLOR) "RGBA" else "XYZW"
                val axes = if (field.values.size < 2) emptyList() else field.values.indices.map { axisNames.getOrNull(it)?.toString() ?: it.toString() }
                val name = field.displayName(titles).takeIf { counts[it] == 1 } ?: field.name
                Choice(DriverProperty(DriverTarget(address, key), field.name), name, axes)
            }
            if (choices.isNotEmpty()) put(group, choices)
        }
    }
}

@Composable
private fun PropertyChoice(id: String, value: DriverProperty, change: (DriverProperty) -> Unit) {
    val owner = LocalInspectorSceneOwner.current
    val address = value.target.node
    SceneAddressField(null, null, address, false, "$id-node", allowExternal = false) { next ->
        if (next != null && next != address) {
            change(if (value.target.id == null) value.copy(target = DriverTarget(next)) else emptyProperty(next))
        }
    }
    val node = owner?.resolveOwner(address) ?: return
    if (node.scene !== owner.scene) return
    val transforms = if (node !is SceneObject) emptyList() else DriverTransform.entries.map {
        Choice(DriverProperty(address, it, 0), it.title(), listOf("X", "Y", "Z"))
    }
    val groups = componentChoices(node, address)
    val group = groups.entries.find { (_, options) -> options.any { it.matches(value) } }
    val choice = (group?.value ?: transforms).find { it.matches(value) }
    group?.let { Text(it.key, tags = listOf("driver-source")) }
    val label = when {
        choice != null -> choice.label
        value.property.isEmpty() -> Lang.Hollowengine.Gui.Drivers.PICK.lang
        else -> Lang.Hollowengine.Gui.Drivers.MISSING.lang + " (" + value.property + ")"
    }
    var open by remember(id) { mutableStateOf(false) }
    fun item(option: Choice) = UiDropdownItem(option.label, mark = UiMenuParts.radio(option == choice)) {
        change(option.property.copy(channel = value.channel.takeIf { it in option.axes.indices } ?: 0))
    }
    val items = if (!open) emptyList() else buildList {
        transforms.mapTo(this, ::item)
        groups.entries.forEachIndexed { index, (name, choices) ->
            add(UiDropdownItem(name, separatorBefore = index == 0 && transforms.isNotEmpty(),
                children = choices.map(::item), childSearch = Lang.Hollowengine.Gui.Drivers.SEARCH.lang.takeIf { choices.size > 8 }))
        }
    }
    UiDropdown("$id-target", label, open, { open = it }, items, search = Lang.Hollowengine.Gui.Drivers.SEARCH.lang)
    if (choice != null && choice.axes.isNotEmpty()) {
        PillFlow("$id-axes") {
            choice.axes.forEachIndexed { index, axis ->
                Pill(axis, value.channel == index, "$id-axis-$index") { change(value.copy(channel = index)) }
            }
        }
    }
}
