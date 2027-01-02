package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.KSerializer
import kotlinx.serialization.modules.PolymorphicModuleBuilder
import kotlinx.serialization.modules.SerializersModuleBuilder
import kotlinx.serialization.modules.polymorphic
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionPoints
import ru.hollowhorizon.hollowengine.common.utils.nbt.TagModuleRevision
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.modules.*
import ru.hollowhorizon.hollowengine.common.scene.ComponentConfig
import kotlin.reflect.KClass
import ru.hollowhorizon.hollowengine.generated.Lang

/**
 * One kind of emitter module. How it is stored, what the editor calls it, and which nodes accept it.
 */
class VfxModuleType<S : VfxModuleSpec>(
    val id: String,
    val specClass: KClass<S>,
    val serializer: KSerializer<S>,
    val titleKey: String,
    val createDefault: (() -> S)? = null,
    val appliesTo: (ComponentConfig) -> Boolean = { true },
    val repeatable: Boolean = false,
) {
    val key: ResourceLocation = id.rl
}

object VfxModuleTypes {
    val point = ExtensionPoints.create<VfxModuleType<*>>("hollowengine:vfx/module_types".rl)

    init {
        point.onChange(TagModuleRevision::invalidate)

        register(
            VfxModuleType(
                id = "hollowengine:vfx/velocity_over_lifetime",
                specClass = VfxVelocityOverLifetimeSpec::class,
                serializer = VfxVelocityOverLifetimeSpec.serializer(),
                titleKey = Lang.Hollowengine.Gui.Vfx.MODULE_VELOCITY_OVER_LIFETIME,
                createDefault = { VfxVelocityOverLifetimeSpec() },
            )
        )
        register(
            VfxModuleType(
                id = "hollowengine:vfx/force",
                specClass = VfxForceSpec::class,
                serializer = VfxForceSpec.serializer(),
                titleKey = Lang.Hollowengine.Gui.Vfx.MODULE_FORCE,
                createDefault = { VfxForceSpec() },
                repeatable = true,
            )
        )
        register(
            VfxModuleType(
                id = "hollowengine:vfx/noise",
                specClass = VfxNoiseSpec::class,
                serializer = VfxNoiseSpec.serializer(),
                titleKey = Lang.Hollowengine.Gui.Vfx.MODULE_NOISE,
                createDefault = { VfxNoiseSpec() },
            )
        )
        register(
            VfxModuleType(
                id = "hollowengine:vfx/collision",
                specClass = VfxCollisionSpec::class,
                serializer = VfxCollisionSpec.serializer(),
                titleKey = Lang.Hollowengine.Gui.Vfx.MODULE_COLLISION,
                createDefault = { VfxCollisionSpec() },
            )
        )
        register(
            VfxModuleType(
                id = "hollowengine:vfx/uv_animation",
                specClass = VfxUvAnimationSpec::class,
                serializer = VfxUvAnimationSpec.serializer(),
                titleKey = Lang.Hollowengine.Gui.Vfx.MODULE_UV_ANIMATION,
                createDefault = { VfxUvAnimationSpec() },
            )
        )
    }

    fun register(type: VfxModuleType<*>): ExtensionHandle = point.register(type.key, type)

    val all: List<VfxModuleType<*>> get() = point.extensions

    fun of(spec: VfxModuleSpec): VfxModuleType<*>? = all.firstOrNull { it.specClass.isInstance(spec) }

    fun forEmitter(emitter: ComponentConfig): List<VfxModuleType<*>> = all.filter { it.appliesTo(emitter) }

    fun registerInto(builder: SerializersModuleBuilder) {
        builder.polymorphic(VfxModuleSpec::class) {
            all.forEach { type -> subclass(type) }
            defaultDeserializer { typeId -> typeId?.let(UnknownVfxModuleSpec::deserializerFor) }
        }
        builder.polymorphicDefaultSerializer(VfxModuleSpec::class) { spec ->
            (spec as? UnknownVfxModuleSpec)?.serializer()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun PolymorphicModuleBuilder<VfxModuleSpec>.subclass(type: VfxModuleType<*>) = subclass(
        type.specClass as KClass<VfxModuleSpec>,
        type.serializer as KSerializer<VfxModuleSpec>,
    )
}
