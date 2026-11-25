package ru.hollowhorizon.hollowengine.common.addons.components

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonContext
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonEntrypoint
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonEventRegistrar
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@Serializable
@SerialName("test:addon_local_component")
@Registerable
internal data class TestLocalAddonComponent(val label: String = "local")

@Serializable
@SerialName("test:addon_sync_component")
@Registerable
@Syncable
internal data class TestSyncAddonComponent(val count: Int = 1)

class AddonComponentRegistrationTest {
    @Test
    fun `registerAnnotated registers @Registerable and @Syncable components with matching sync policy and unregisters cleanly`() {
        val localId = "test:addon_local_component".rl
        val syncId = "test:addon_sync_component".rl

        val localHandle = ComponentDescriptorRegistry.registerAnnotated(TestLocalAddonComponent::class.java)
        try {
            val descriptor = assertNotNull(ComponentDescriptorRegistry.descriptorOrNull(localId))
            assertEquals(ComponentSyncPolicy.NONE, descriptor.syncPolicy)
            assertEquals(descriptor, ComponentDescriptorRegistry.descriptorOrNull(TestLocalAddonComponent::class))
        } finally {
            localHandle.close()
        }
        assertNull(ComponentDescriptorRegistry.descriptorOrNull(localId))
        assertNull(ComponentDescriptorRegistry.descriptorOrNull(TestLocalAddonComponent::class))

        val syncHandle = ComponentDescriptorRegistry.registerAnnotated(TestSyncAddonComponent::class.java)
        try {
            val descriptor = assertNotNull(ComponentDescriptorRegistry.descriptorOrNull(syncId))
            assertEquals(ComponentSyncPolicy.SYNC, descriptor.syncPolicy)
            assertEquals(descriptor, ComponentDescriptorRegistry.descriptorOrNull(TestSyncAddonComponent::class))
        } finally {
            syncHandle.close()
        }
        assertNull(ComponentDescriptorRegistry.descriptorOrNull(syncId))
        assertNull(ComponentDescriptorRegistry.descriptorOrNull(TestSyncAddonComponent::class))
    }

    @Test
    fun `HollowAddonEventRegistrar scans addon artifact for @Registerable components and closes handles on scope cancel`() {
        val localId = "test:addon_local_component".rl
        val syncId = "test:addon_sync_component".rl
        val artifactRoot = File(TestSyncAddonComponent::class.java.protectionDomain.codeSource.location.toURI())
        val scope = CoroutineScope(Job())
        val entrypoint = object : HollowAddonEntrypoint {
            override suspend fun load(context: HollowAddonContext, scope: CoroutineScope) = Unit
        }

        try {
            HollowAddonEventRegistrar.register(
                artifactFile = artifactRoot,
                classLoader = TestSyncAddonComponent::class.java.classLoader,
                addonId = "test_addon_components",
                entrypoint = entrypoint,
                scope = scope,
                packagePrefix = "ru.hollowhorizon.hollowengine.common.addons.components",
            )

            assertEquals(ComponentSyncPolicy.NONE, ComponentDescriptorRegistry.descriptorOrNull(localId)?.syncPolicy)
            assertEquals(ComponentSyncPolicy.SYNC, ComponentDescriptorRegistry.descriptorOrNull(syncId)?.syncPolicy)
        } finally {
            scope.cancel()
        }

        assertNull(ComponentDescriptorRegistry.descriptorOrNull(localId))
        assertNull(ComponentDescriptorRegistry.descriptorOrNull(syncId))
        assertNull(ComponentDescriptorRegistry.descriptorOrNull(TestLocalAddonComponent::class))
        assertNull(ComponentDescriptorRegistry.descriptorOrNull(TestSyncAddonComponent::class))
    }
}
