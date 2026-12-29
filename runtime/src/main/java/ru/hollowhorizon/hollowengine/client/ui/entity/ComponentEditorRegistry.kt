package ru.hollowhorizon.hollowengine.client.ui.entity

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.SceneComponentScope
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.registerSurfaceEditors
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.registerMaterialEditors
import ru.hollowhorizon.hollowengine.client.ui.inspector.withField
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.ComponentConfig
import ru.hollowhorizon.hollowengine.common.scene.SpotLight
import kotlin.reflect.KClass

internal val LocalEntityEditorSession: ProvidableCompositionLocal<EntityEditorSession?> = compositionLocalOf { null }

class ComponentEditorScope internal constructor(
    private val entry: ComponentEntry,
    private val draft: JsonObject?,
    private val submit: (Any) -> Unit,
    private val apply: (JsonObject) -> Unit,
) {
    val component: Any get() = entry.value
    val id: ResourceLocation get() = entry.id
    val json: JsonObject by lazy(LazyThreadSafetyMode.NONE) { draft ?: requireNotNull(entry.json) }

    fun set(field: String, value: JsonElement) = apply(json.withField(field, value))

    fun replace(document: JsonObject) = apply(document)

    fun change(value: Any) = submit(value)
}

typealias ComponentEditorContent = @Composable (ComponentEditorScope) -> Unit

/** Replaces the scene inspector body. Call Fields() for any automatically generated controls. */
fun interface SceneComponentEditor<T : Component> {
    @Composable
    fun SceneComponentScope<T>.Content()
}

internal class ComponentEditorRegistration(
    val content: ComponentEditorContent,
    val replacesFields: Boolean,
    val before: Boolean,
)

/**
 * Extra UI for a specific component.
 */
object ComponentEditors {
    private val registry = LinkedHashMap<ResourceLocation, ComponentEditorRegistration>()
    private val sceneEditors = mutableStateMapOf<KClass<out Component>, SceneComponentEditor<*>>()

    init {
        registerSurfaceEditors()
        registerMaterialEditors()
        register(SpotLight::class) {
            if (current[SpotLight::projection] == null) Fields()
            else Fields(exclude = setOf(SpotLight::innerAngle.name, SpotLight::outerAngle.name))
        }
    }

    /** A more specific class can override a base editor, including for a sided implementation. */
    fun <T : Component> register(type: KClass<T>, editor: SceneComponentEditor<T>): ExtensionHandle {
        sceneEditors[type] = editor
        return ExtensionHandle { if (sceneEditors[type] === editor) sceneEditors.remove(type) }
    }

    @Suppress("UNCHECKED_CAST")
    internal fun sceneEditor(value: ComponentConfig): SceneComponentEditor<Component>? {
        var type: Class<*>? = value.type.type.java
        while (type != null && Component::class.java.isAssignableFrom(type)) {
            sceneEditors[type.asSubclass(Component::class.java).kotlin]?.let { return it as SceneComponentEditor<Component> }
            type = type.superclass
        }
        return null
    }

    /**
     * @param before draws the extra UI above the generated fields instead of below them.
     * @param replacesFields hides the generated fields entirely.
     */
    fun register(
        id: ResourceLocation,
        before: Boolean = false,
        replacesFields: Boolean = false,
        content: ComponentEditorContent,
    ) {
        registry[id] = ComponentEditorRegistration(content, replacesFields, before)
    }

    fun unregister(id: ResourceLocation) {
        registry.remove(id)
    }

    internal fun of(id: ResourceLocation): ComponentEditorRegistration? = registry[id]
}
