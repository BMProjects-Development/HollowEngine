package ru.hollowhorizon.hollowengine.common.attachments.components

import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.SerializersModuleBuilder
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.serializerOrNull
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.LooseOnDeath
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.api.schema.ComponentCodec
import ru.hollowhorizon.hollowengine.api.schema.ComponentSchema
import ru.hollowhorizon.hollowengine.common.colliders.ColliderShapeTypes
import ru.hollowhorizon.hollowengine.common.models.AnimatorLayerTypes
import ru.hollowhorizon.hollowengine.common.models.AnimatorStateTypes
import ru.hollowhorizon.hollowengine.common.registry.system.MutableRegistry
import ru.hollowhorizon.hollowengine.common.registry.system.RegistryManager
import ru.hollowhorizon.hollowengine.common.registry.system.RegistryState
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.ComponentRules
import ru.hollowhorizon.hollowengine.common.sounds.SoundFilterTypes
import ru.hollowhorizon.hollowengine.common.utils.JavaHacks
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.nbt.TagModuleRevision
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxModuleTypes
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import kotlin.reflect.KClass
import kotlin.reflect.full.findAnnotation

enum class ComponentPersistencePolicy {
    PERSIST, LOOSE_ON_DEATH,
}

enum class ComponentSyncPolicy {
    NONE, SYNC,
}

data class ComponentDescriptor<T : Any>(
    val id: ResourceLocation,
    val value: KClass<T>,
    val serializer: KSerializer<T>,
    val persistencePolicy: ComponentPersistencePolicy = ComponentPersistencePolicy.PERSIST,
    val syncPolicy: ComponentSyncPolicy = ComponentSyncPolicy.NONE,
) {
    val rules: ComponentRules get() = ComponentRules.of(value.java)

    fun create(): T = when (serializer) {
        is ComponentCodec<T> -> serializer.createInstance()
        else -> NBTFormat.deserialize(serializer, CompoundTag())
    }

    internal val networkSerializer by lazy {
        if (serializer is ComponentCodec<T>) {
            ComponentCodec(id.toString(), ComponentSchema.forClass(value.java).synced, serializer::createInstance)
        } else serializer
    }
}

object ComponentDescriptorRegistry :
    MutableRegistry<ComponentDescriptor<*>> by RegistryManager.create("hollowengine:component_descriptors".rl) {
    private val mutableRegistry: MutableRegistry<ComponentDescriptor<*>>
        get() = this as MutableRegistry<ComponentDescriptor<*>>

    private fun ensureRegisteringState() {
        when (state) {
            RegistryState.FROZEN -> {
                mutableRegistry.unfreeze()
                mutableRegistry.unbake()
            }

            RegistryState.BAKED -> mutableRegistry.unbake()
            RegistryState.CONSTRUCTING,
            RegistryState.REGISTERING,
                -> Unit
        }
    }

    fun register(descriptor: ComponentDescriptor<*>): ComponentDescriptor<*> {
        requireStructuralEquality(descriptor)
        ensureRegisteringState()
        mutableRegistry.register(descriptor.id) { descriptor }
        mutableRegistry.bake()
        TagModuleRevision.invalidate()
        return descriptor
    }

    @OptIn(InternalSerializationApi::class)
    internal fun registerAnnotated(type: Class<*>): ExtensionHandle {
        val component = type.kotlin
        val key = component.findAnnotation<SerialName>()?.value?.rl
            ?: error("@SerialName not found for class ${type.simpleName}")
        if (Component::class.java.isAssignableFrom(type)) {
            return registerComponent(type.asSubclass(Component::class.java), key)
        }
        val serializer = component.serializerOrNull() ?: error("${type.simpleName} must be serializable!")
        val descriptor = register(
            ComponentDescriptor(
                id = key,
                value = component,
                serializer = JavaHacks.forceCast(serializer),
                persistencePolicy = if (type.hasAnnotationNamed(LooseOnDeath::class)) {
                    ComponentPersistencePolicy.LOOSE_ON_DEATH
                } else {
                    ComponentPersistencePolicy.PERSIST
                },
                syncPolicy = if (type.hasAnnotationNamed(Syncable::class)) {
                    ComponentSyncPolicy.SYNC
                } else {
                    ComponentSyncPolicy.NONE
                },
            )
        )
        return ExtensionHandle { unregisterDescriptor(descriptor.id) }
    }

    private fun <T : Component> registerComponent(type: Class<T>, key: ResourceLocation): ExtensionHandle {
        val schema = ComponentSchema.forClass(type)
        val constructor = MethodHandles.publicLookup().findStatic(type, "heCreate", MethodType.methodType(type))
        val factory = { type.cast(constructor.invoke()) }
        val descriptor = ComponentDescriptor(
            key, type.kotlin, ComponentCodec(key.toString(), schema.configuration, factory),
            if (type.hasAnnotationNamed(LooseOnDeath::class)) ComponentPersistencePolicy.LOOSE_ON_DEATH
            else ComponentPersistencePolicy.PERSIST,
            if (schema.synced.isEmpty()) ComponentSyncPolicy.NONE else ComponentSyncPolicy.SYNC,
        )
        register(descriptor)
        return ExtensionHandle { unregisterDescriptor(key) }
    }

    private fun Class<*>.hasAnnotationNamed(annotationClass: KClass<out Annotation>): Boolean {
        val expectedName = annotationClass.java.name
        return declaredAnnotations.any { it.annotationClass.java.name == expectedName }
    }

    /**
     * A synced component is compared against the last value the clients were told, so identity equality
     * makes every write look like a change and resends the component on every tick that touches it.
     */
    private fun requireStructuralEquality(descriptor: ComponentDescriptor<*>) {
        if (descriptor.syncPolicy != ComponentSyncPolicy.SYNC || descriptor.serializer is ComponentCodec<*>) return
        val equals = runCatching { descriptor.value.java.getMethod("equals", Any::class.java) }.getOrNull()
        if (equals != null && equals.declaringClass != Any::class.java) return

        error(
            "Component ${descriptor.id} is @Syncable but does not override equals(). " + "Make ${descriptor.value.simpleName} a data class, or implement equals()/hashCode(), " + "otherwise it is resent to every tracking client on every write."
        )
    }

    fun unregisterDescriptor(id: ResourceLocation): Boolean {
        ensureRegisteringState()
        val removed = mutableRegistry.unregister(id)
        mutableRegistry.bake()
        TagModuleRevision.invalidate()
        return removed
    }

    fun descriptorOrNull(id: ResourceLocation): ComponentDescriptor<*>? = getOrNull(id)

    fun descriptorOrNull(type: KClass<*>): ComponentDescriptor<*>? = firstOrNull { it.value.value == type }?.value

    fun idFor(type: KClass<*>): ResourceLocation? = descriptorOrNull(type)?.id

    fun isLooseOnDeath(component: Any): Boolean =
        descriptorOrNull(component::class)?.persistencePolicy == ComponentPersistencePolicy.LOOSE_ON_DEATH

    fun serializersModule(): SerializersModule = SerializersModule {
        polymorphic(Any::class) {
            ComponentDescriptorRegistry.map { it.value }.forEach { descriptor ->
                @Suppress("UNCHECKED_CAST") subclass(
                    descriptor.value as KClass<Any>, descriptor.serializer as KSerializer<Any>
                )
            }
        }
        AnimatorLayerTypes.registerInto(this)
        AnimatorStateTypes.registerInto(this)
        ColliderShapeTypes.registerInto(this)
        registerVfxNodesInto(this)
        VfxModuleTypes.registerInto(this)
        SoundFilterTypes.registerInto(this)
    }

    fun registerVfxNodesInto(builder: SerializersModuleBuilder) {
        val specs = map { it.value }.filter { VfxNodeSpec::class.java.isAssignableFrom(it.value.java) }
        if (specs.isEmpty()) return
        builder.polymorphic(VfxNodeSpec::class) {
            specs.forEach { descriptor ->
                @Suppress("UNCHECKED_CAST") subclass(
                    descriptor.value as KClass<VfxNodeSpec>,
                    descriptor.serializer as KSerializer<VfxNodeSpec>,
                )
            }
        }
    }
}
