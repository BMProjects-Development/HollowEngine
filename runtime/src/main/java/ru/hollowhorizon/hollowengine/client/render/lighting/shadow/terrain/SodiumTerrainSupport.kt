package ru.hollowhorizon.hollowengine.client.render.lighting.shadow.terrain

/** Evaluated by the mixin plugin before Sodium can be loaded. Older renderers have incompatible mesh and queue APIs. */
internal object SodiumTerrainSupport {
    private const val CHUNK = "net/caffeinemc/mods/sodium/client/render/chunk/"
    val available = listOf("ChunkUpdateTypes", "compile/estimation/UploadResourceBudget").all {
        javaClass.classLoader.getResource("$CHUNK$it.class") != null
    }
}
