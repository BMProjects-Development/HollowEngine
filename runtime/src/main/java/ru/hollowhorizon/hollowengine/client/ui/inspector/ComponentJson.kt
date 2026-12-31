@file:OptIn(ExperimentalSerializationApi::class)

package ru.hollowhorizon.hollowengine.client.ui.inspector

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.json.*
import kotlinx.serialization.modules.SerializersModule
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.attachments.editor.VirtualComponentRegistry
import ru.hollowhorizon.hollowengine.common.scene.ComponentRegistry
import ru.hollowhorizon.hollowengine.common.scene.ComponentConfig
import ru.hollowhorizon.hollowengine.common.scene.componentClass
import ru.hollowhorizon.hollowengine.common.ui.scene.SceneStyleModifiers
import ru.hollowhorizon.hollowengine.common.ui.scene.UiStyleModifier
import ru.hollowhorizon.hollowengine.common.utils.math.VectorDescriptors
import ru.hollowhorizon.hollowengine.common.utils.nbt.ContextualTagModule
import ru.hollowhorizon.hollowengine.common.utils.nbt.TagModuleRevision
import kotlin.reflect.KClass

/**
 * JSON adapter for descriptor-based fields. Typed editors can edit their values directly.
 */
internal object ComponentJson {
    @Volatile
    private var cached: Json? = null

    @Volatile
    private var cachedRevision = -1

    val format: Json
        get() {
            val revision = TagModuleRevision.current
            cached?.takeIf { cachedRevision == revision }?.let { return it }
            return Json {
                encodeDefaults = true
                ignoreUnknownKeys = true
                explicitNulls = true
                allowSpecialFloatingPointValues = true
                serializersModule = SerializersModule {
                    include(ContextualTagModule)
                    ComponentRegistry.registerFieldTypes(this)
                }
            }.also {
                cached = it
                cachedRevision = revision
            }
        }

    @Suppress("UNCHECKED_CAST")
    fun serializerOf(type: KClass<*>): KSerializer<Any>? =
        (ComponentRegistry.ofOrNull(type)?.codec
            ?: VirtualComponentRegistry.descriptor(type)?.serializer) as KSerializer<Any>?

    @Suppress("UNCHECKED_CAST")
    fun serializerOf(component: Any, syncOnly: Boolean = false): KSerializer<Any>? {
        if (!syncOnly) return serializerOf(component.componentClass.kotlin)
        val type = ComponentRegistry.typeOf(component) ?: return null
        return type.syncCodec as KSerializer<Any>
    }

    fun idOf(component: Any): ResourceLocation? =
        ComponentRegistry.typeOf(component)?.id
            ?: VirtualComponentRegistry.descriptor(component::class)?.id

    fun encode(component: Any, serializer: KSerializer<Any>? = serializerOf(component)): JsonObject? {
        if (component is ComponentConfig) return buildJsonObject {
            for (field in component.type.schema.configuration) {
                if (field in component) put(field.key, format.encodeToJsonElement(requireNotNull(field.codec), component[field]))
            }
        }
        if (serializer == null) return null
        return runCatching { format.encodeToJsonElement(serializer, component) as? JsonObject }.getOrNull()
    }

    fun decode(serializer: KSerializer<Any>, json: JsonElement): Any? =
        runCatching { format.decodeFromJsonElement(serializer, json) }.getOrNull()

    fun edit(config: ComponentConfig, fields: JsonObject): ComponentConfig? = runCatching {
        fields.entries.fold(config) { result, (key, value) ->
            val field = requireNotNull(config.type.schema[key])
            result.with(field, format.decodeFromJsonElement(requireNotNull(field.codec), value))
        }
    }.getOrNull()

    fun defaultJson(descriptor: SerialDescriptor): JsonElement {
        if (descriptor.isNullable) return JsonNull
        return when (descriptor.kind) {
            PrimitiveKind.BOOLEAN -> JsonPrimitive(false)
            PrimitiveKind.STRING, PrimitiveKind.CHAR -> JsonPrimitive("")
            PrimitiveKind.BYTE, PrimitiveKind.SHORT, PrimitiveKind.INT, PrimitiveKind.LONG -> JsonPrimitive(0)
            PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE -> JsonPrimitive(0.0)
            SerialKind.ENUM -> JsonPrimitive(descriptor.elementNames.firstOrNull().orEmpty())
            StructureKind.LIST -> JsonArray(List(VectorDescriptors.components(descriptor) ?: 0) { defaultJson(descriptor.getElementDescriptor(0)) })
            StructureKind.MAP -> JsonObject(emptyMap())
            StructureKind.CLASS, StructureKind.OBJECT -> JsonObject(
                (0 until descriptor.elementsCount).filterNot(descriptor::isElementOptional).associate { index ->
                    descriptor.getElementName(index) to defaultJson(descriptor.getElementDescriptor(index))
                },
            )

            PolymorphicKind.SEALED, PolymorphicKind.OPEN -> subclassDescriptors(descriptor).firstOrNull()
                ?.let { defaultJsonOfSubclass(it) } ?: JsonObject(emptyMap())

            else -> JsonNull
        }
    }

    fun initialValue(descriptor: SerialDescriptor, json: String?): JsonElement =
        json?.let(format::parseToJsonElement) ?: defaultJson(descriptor)

    /** Use the property's own default when the author enables a previously inherited override. */
    fun modifierValue(owner: ResourceLocation?, field: String): Any? {
        val type = owner?.let(ComponentRegistry::ofOrNull) ?: return null
        if (!UiStyleModifier::class.java.isAssignableFrom(type.type.java)) return null
        val entry = type.schema[field] ?: return null
        return SceneStyleModifiers.defaultValue(type.type.java, entry.index)
    }

    fun modifierDefault(owner: ResourceLocation?, field: String): JsonElement? {
        val value = modifierValue(owner, field) ?: return null
        val entry = owner?.let(ComponentRegistry::ofOrNull)?.schema?.get(field) ?: return null
        return format.encodeToJsonElement(checkNotNull(entry.codec), value)
    }

    private fun defaultJsonOfSubclass(descriptor: SerialDescriptor): JsonObject {
        val body = defaultJson(descriptor) as? JsonObject ?: JsonObject(emptyMap())
        return JsonObject(body + (format.configuration.classDiscriminator to JsonPrimitive(descriptor.serialName)))
    }

    /** The kinds a polymorphic field can hold: those of a sealed class, or those registered for an open one. */
    fun subclassDescriptors(descriptor: SerialDescriptor): List<SerialDescriptor> {
        if (descriptor.kind == PolymorphicKind.OPEN) return format.serializersModule.getPolymorphicDescriptors(descriptor)
        if (descriptor.elementsCount < 2) return emptyList()
        return descriptor.getElementDescriptor(1).elementDescriptors.toList()
    }

    fun discriminatorOf(value: JsonElement): String? =
        (value as? JsonObject)?.get(format.configuration.classDiscriminator)?.jsonPrimitive?.contentOrNull

    fun withDiscriminator(body: JsonObject, serialName: String): JsonObject =
        JsonObject(body + (format.configuration.classDiscriminator to JsonPrimitive(serialName)))

    fun defaultOfSubclass(descriptor: SerialDescriptor): JsonObject = defaultJsonOfSubclass(descriptor)
}

/** Replaces one entry of a JSON object, keeping the order of the other. */
internal fun JsonObject.withField(name: String, value: JsonElement): JsonObject =
    JsonObject(LinkedHashMap(this).apply { put(name, value) })

/** Replaces one entry of a JSON array. */
internal fun JsonArray.withItem(index: Int, value: JsonElement): JsonArray =
    JsonArray(toMutableList().apply { if (index in indices) set(index, value) })

internal fun JsonArray.withoutItem(index: Int): JsonArray =
    JsonArray(toMutableList().apply { if (index in indices) removeAt(index) })

internal fun JsonArray.withItemAdded(value: JsonElement): JsonArray = JsonArray(this + value)

/** Renames a map key in place, so editing a key does not send it to the end of the map. */
internal fun JsonObject.withKeyRenamed(from: String, to: String): JsonObject {
    if (from == to || to in this) return this
    return JsonObject(LinkedHashMap<String, JsonElement>().also { result ->
        forEach { (key, value) -> result[if (key == from) to else key] = value }
    })
}

internal fun JsonObject.withoutField(name: String): JsonObject =
    JsonObject(LinkedHashMap(this).apply { remove(name) })
