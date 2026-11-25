package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.KSerializer
import kotlinx.serialization.modules.PolymorphicModuleBuilder
import kotlinx.serialization.modules.SerializersModuleBuilder
import kotlinx.serialization.modules.polymorphic
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionPoints
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.nbt.TagModuleRevision
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.modules.*
import kotlin.reflect.KClass

/**
 * One kind of node component an effect may contain: how it is stored, and what the editor calls and names it.
 */
class VfxNodeType<S : VfxNodeSpec>(
    val id: String,
    val specClass: KClass<S>,
    val serializer: KSerializer<S>,
    val titleKey: String,
    val icon: String? = null,
    val createDefault: (() -> S)? = null,
    val defaultName: String = id.substringAfterLast('/').replaceFirstChar(Char::uppercaseChar),
    val defaultTransform: VfxTransform = VfxTransform.IDENTITY,
    val defaultChildren: List<Pair<String, () -> VfxNodeSpec>> = emptyList(),
) {
    val key: ResourceLocation = id.rl
}

object VfxNodeTypes {
    val point = ExtensionPoints.create<VfxNodeType<*>>("hollowengine:vfx/node_types".rl)

    const val GROUP_ICON = "hollowengine:textures/gui/icons/vfx/node_group.svg"

    init {
        point.onChange(VfxModuleRevision::invalidate)

        builtIn(
            "emitter", VfxEmitterSpec.serializer(), "vfx/node_emitter.svg",
            defaultName = "Emitter",
            defaultChildren = listOf("Plane" to { VfxPlaneSpec() }),
        ) { VfxEmitterSpec() }
        builtIn("plane", VfxPlaneSpec.serializer(), "vfx/node_plane.svg", "Plane") { VfxPlaneSpec() }
        builtIn("cube", VfxCubeSpec.serializer(), "vfx/node_cube.svg", "Cube") { VfxCubeSpec() }
        builtIn("sphere", VfxSphereSpec.serializer(), "vfx/node_sphere.svg", "Sphere") { VfxSphereSpec() }
        builtIn("cylinder", VfxCylinderSpec.serializer(), "vfx/node_cylinder.svg", "Cylinder") { VfxCylinderSpec() }
        builtIn("model", VfxModelSpec.serializer(), "vfx/node_model.svg", "Model") { VfxModelSpec() }
        builtIn("trail", VfxTrailSpec.serializer(), "vfx/node_trail.svg", "Trail") { VfxTrailSpec() }
        builtIn("beam", VfxBeamSpec.serializer(), "vfx/node_beam.svg", "Beam") { VfxBeamSpec() }
        builtIn("post_effect", VfxPostEffectSpec.serializer(), "vfx/node_post_effect.svg", "Post Effect") {
            VfxPostEffectSpec()
        }
        builtIn(
            "sky", VfxSkySpec.serializer(), "vfx/node_sky.svg", "Sky",
            defaultTransform = VfxTransform(position = Vec3f(0f, 200f, 0f)),
        ) { VfxSkySpec() }
        builtIn("camera_shake", VfxCameraShakeSpec.serializer(), "vfx/node_camera_shake.svg", "Camera Shake") {
            VfxCameraShakeSpec()
        }
        builtIn("sound", VfxSoundSpec.serializer(), "vfx/node_sound.svg", "Sound") { VfxSoundSpec() }
        builtIn("decal", VfxDecalSpec.serializer(), "vfx/node_decal.svg", "Decal") { VfxDecalSpec() }
    }

    private inline fun <reified S : VfxNodeSpec> builtIn(
        name: String,
        serializer: KSerializer<S>,
        icon: String,
        defaultName: String,
        defaultTransform: VfxTransform = VfxTransform.IDENTITY,
        defaultChildren: List<Pair<String, () -> VfxNodeSpec>> = emptyList(),
        noinline createDefault: () -> S,
    ) = registerLegacy(
        VfxNodeType(
            id = "hollowengine:vfx/$name",
            specClass = S::class,
            serializer = serializer,
            titleKey = "hollowengine.gui.vfx.node_$name",
            icon = "hollowengine:textures/gui/icons/$icon",
            createDefault = createDefault,
            defaultName = defaultName,
            defaultTransform = defaultTransform,
            defaultChildren = defaultChildren,
        )
    )

    private fun registerLegacy(type: VfxNodeType<*>): ExtensionHandle = point.register(type.key, type)

    fun <S : VfxNodeSpec> register(type: VfxNodeType<S>): ExtensionHandle {
        val handle = registerLegacy(type)
        if (ComponentDescriptorRegistry.descriptorOrNull(type.specClass) != null) return handle
        try {
            ComponentDescriptorRegistry.register(
                ComponentDescriptor(
                    type.key, type.specClass, type.serializer, syncPolicy = ComponentSyncPolicy.SYNC, defaultFactory = type.createDefault,
                )
            )
        } catch (failure: Exception) {
            handle.close()
            throw failure
        }
        return ExtensionHandle {
            handle.close()
            ComponentDescriptorRegistry.unregisterDescriptor(type.key)
        }
    }

    val all: List<VfxNodeType<*>> get() = point.extensions

    fun of(spec: VfxNodeSpec): VfxNodeType<*>? = all.firstOrNull { it.specClass.isInstance(spec) }

    fun registerInto(builder: SerializersModuleBuilder) {
        builder.polymorphic(VfxNodeSpec::class) {
            all.forEach { type -> subclass(type) }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun PolymorphicModuleBuilder<VfxNodeSpec>.subclass(type: VfxNodeType<*>) = subclass(
        type.specClass as KClass<VfxNodeSpec>,
        type.serializer as KSerializer<VfxNodeSpec>,
    )
}

/**
 * One kind of emitter module. How it is stored, what the editor calls it, and which nodes accept it.
 */
class VfxModuleType<S : VfxModuleSpec>(
    val id: String,
    val specClass: KClass<S>,
    val serializer: KSerializer<S>,
    val titleKey: String,
    val createDefault: (() -> S)? = null,
    val appliesTo: (VfxEmitterSpec) -> Boolean = { true },
    val repeatable: Boolean = false,
) {
    val key: ResourceLocation = id.rl
}

object VfxModuleTypes {
    val point = ExtensionPoints.create<VfxModuleType<*>>("hollowengine:vfx/module_types".rl)

    init {
        point.onChange(VfxModuleRevision::invalidate)

        register(
            VfxModuleType(
                id = "hollowengine:vfx/velocity_over_lifetime",
                specClass = VfxVelocityOverLifetimeSpec::class,
                serializer = VfxVelocityOverLifetimeSpec.serializer(),
                titleKey = "hollowengine.gui.vfx.module_velocity_over_lifetime",
                createDefault = { VfxVelocityOverLifetimeSpec() },
            )
        )
        register(
            VfxModuleType(
                id = "hollowengine:vfx/force",
                specClass = VfxForceSpec::class,
                serializer = VfxForceSpec.serializer(),
                titleKey = "hollowengine.gui.vfx.module_force",
                createDefault = { VfxForceSpec() },
                repeatable = true,
            )
        )
        register(
            VfxModuleType(
                id = "hollowengine:vfx/noise",
                specClass = VfxNoiseSpec::class,
                serializer = VfxNoiseSpec.serializer(),
                titleKey = "hollowengine.gui.vfx.module_noise",
                createDefault = { VfxNoiseSpec() },
            )
        )
        register(
            VfxModuleType(
                id = "hollowengine:vfx/collision",
                specClass = VfxCollisionSpec::class,
                serializer = VfxCollisionSpec.serializer(),
                titleKey = "hollowengine.gui.vfx.module_collision",
                createDefault = { VfxCollisionSpec() },
            )
        )
        register(
            VfxModuleType(
                id = "hollowengine:vfx/uv_animation",
                specClass = VfxUvAnimationSpec::class,
                serializer = VfxUvAnimationSpec.serializer(),
                titleKey = "hollowengine.gui.vfx.module_uv_animation",
                createDefault = { VfxUvAnimationSpec() },
            )
        )
    }

    fun register(type: VfxModuleType<*>): ExtensionHandle = point.register(type.key, type)

    val all: List<VfxModuleType<*>> get() = point.extensions

    fun of(spec: VfxModuleSpec): VfxModuleType<*>? = all.firstOrNull { it.specClass.isInstance(spec) }

    fun forEmitter(emitter: VfxEmitterSpec): List<VfxModuleType<*>> = all.filter { it.appliesTo(emitter) }

    fun registerInto(builder: SerializersModuleBuilder) {
        builder.polymorphic(VfxModuleSpec::class) {
            all.forEach { type -> subclass(type) }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun PolymorphicModuleBuilder<VfxModuleSpec>.subclass(type: VfxModuleType<*>) = subclass(
        type.specClass as KClass<VfxModuleSpec>,
        type.serializer as KSerializer<VfxModuleSpec>,
    )
}

/**
 * Says when the serializers module of [VfxFormat] has to be built again, which is whenever an addon
 * registers a node or module kind.
 */
object VfxModuleRevision {
    @Volatile
    var current: Int = 0
        private set

    @Synchronized
    fun invalidate() {
        current++
        TagModuleRevision.invalidate()
    }
}
