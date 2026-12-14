package ru.hollowhorizon.hollowengine.client.vfx

import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.AnimatorComponent
import ru.hollowhorizon.hollowengine.common.scene.ComponentRegistry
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
    Decal::class.java,
)

internal fun registerVfxDescriptorsForTest(
    vararg extra: Class<*>,
): List<ExtensionHandle> {
    val handles = ArrayList<ExtensionHandle>()
    (BUILT_IN_VFX_NODE_SPECS + AnimatorComponent::class.java + extra).forEach { type ->
        if (ComponentRegistry.ofOrNull(type.kotlin) == null) {
            handles += ComponentRegistry.registerAnnotated(type)
        }
    }
    return handles
}
