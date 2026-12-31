package ru.hollowhorizon.hollowengine.client.render.decals

import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper
import ru.hollowhorizon.hollowengine.fabric.internal.rendering.IrisShaderPatches

internal object ProjectedDecals {
    fun active(): Boolean {
        val frame = WorldViews.current.sceneLights ?: return false
        if (frame.studio) return false
        return !IrisHelper.shaderPackInUse() || IrisShaderPatches.hasWorldLighting()
    }
}
