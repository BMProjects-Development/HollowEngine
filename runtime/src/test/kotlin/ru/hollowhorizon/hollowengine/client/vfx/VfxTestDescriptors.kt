package ru.hollowhorizon.hollowengine.client.vfx

import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.models.AnimatorComponent
import ru.hollowhorizon.hollowengine.common.vfx.*

internal val BUILT_IN_VFX_NODE_SPECS: List<Class<out VfxNodeSpec>> = listOf(
    VfxEmitterSpec::class.java,
    VfxPlaneSpec::class.java,
    VfxCubeSpec::class.java,
    VfxSphereSpec::class.java,
    VfxCylinderSpec::class.java,
    VfxModelSpec::class.java,
    VfxTrailSpec::class.java,
    VfxBeamSpec::class.java,
    VfxPostEffectSpec::class.java,
    VfxSkySpec::class.java,
    VfxCameraShakeSpec::class.java,
    VfxSoundSpec::class.java,
    VfxDecalSpec::class.java,
)

internal fun registerVfxDescriptorsForTest(
    vararg extra: Class<*>,
): List<ExtensionHandle> {
    val handles = ArrayList<ExtensionHandle>()
    (BUILT_IN_VFX_NODE_SPECS + AnimatorComponent::class.java + extra).forEach { type ->
        if (ComponentDescriptorRegistry.descriptorOrNull(type.kotlin) == null) {
            handles += ComponentDescriptorRegistry.registerAnnotated(type)
        }
    }
    return handles
}
