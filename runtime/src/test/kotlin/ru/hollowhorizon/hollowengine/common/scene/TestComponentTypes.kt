package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import kotlin.reflect.KClass

/** Releases only component registrations made by this test. */
internal class TestComponentTypes : AutoCloseable {
    private val handles = mutableListOf<ExtensionHandle>()

    fun register(type: KClass<out Component>) {
        if (ComponentRegistry.ofOrNull(type) == null) handles += ComponentRegistry.registerAnnotated(type.java)
    }

    fun register(id: ResourceLocation, type: KClass<out Component>, synced: Boolean? = null) {
        if (ComponentRegistry.ofOrNull(type) != null) return
        ComponentRegistry.register(id, type, synced = synced)
        handles += ExtensionHandle { ComponentRegistry.unregister(id) }
    }

    override fun close() {
        handles.asReversed().forEach { it.close() }
        handles.clear()
    }
}
