package ru.hollowhorizon.hollowengine.common.addons.components

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonContext
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonEntrypoint
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonEventRegistrar
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.ComponentRegistry
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@SerialName("test:addon_local_component")
@Registerable
internal class TestLocalAddonComponent(var label: String = "local") : Component()

@SerialName("test:addon_sync_component")
@Registerable
@Syncable
internal class TestSyncAddonComponent(var count: Int = 1) : Component()

class AddonComponentRegistrationTest {
    @Test
    fun `registerAnnotated registers @Registerable and @Syncable components with matching sync policy and unregisters cleanly`() {
        val localId = "test:addon_local_component".rl
        val syncId = "test:addon_sync_component".rl

        val localHandle = ComponentRegistry.registerAnnotated(TestLocalAddonComponent::class.java)
        try {
            val type = assertNotNull(ComponentRegistry.ofOrNull(localId))
            assertFalse(type.synced)
            assertEquals(type, ComponentRegistry.ofOrNull(TestLocalAddonComponent::class))
        } finally {
            localHandle.close()
        }
        assertNull(ComponentRegistry.ofOrNull(localId))
        assertNull(ComponentRegistry.ofOrNull(TestLocalAddonComponent::class))

        val syncHandle = ComponentRegistry.registerAnnotated(TestSyncAddonComponent::class.java)
        try {
            val type = assertNotNull(ComponentRegistry.ofOrNull(syncId))
            assertTrue(type.synced)
            assertEquals(type, ComponentRegistry.ofOrNull(TestSyncAddonComponent::class))
        } finally {
            syncHandle.close()
        }
        assertNull(ComponentRegistry.ofOrNull(syncId))
        assertNull(ComponentRegistry.ofOrNull(TestSyncAddonComponent::class))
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

            assertEquals(false, ComponentRegistry.ofOrNull(localId)?.synced)
            assertEquals(true, ComponentRegistry.ofOrNull(syncId)?.synced)
        } finally {
            scope.cancel()
        }

        assertNull(ComponentRegistry.ofOrNull(localId))
        assertNull(ComponentRegistry.ofOrNull(syncId))
        assertNull(ComponentRegistry.ofOrNull(TestLocalAddonComponent::class))
        assertNull(ComponentRegistry.ofOrNull(TestSyncAddonComponent::class))
    }
}
