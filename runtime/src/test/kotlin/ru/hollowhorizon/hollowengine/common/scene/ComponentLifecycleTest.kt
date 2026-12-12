package ru.hollowhorizon.hollowengine.common.scene

import kotlin.test.*

class ComponentLifecycleTest {
    private class Probe : Component() {
        val calls = mutableListOf<String>()
        override fun onAwake() { calls += "awake" }
        override fun onEnable() { calls += "enable" }
        override fun onDisable() { calls += "disable" }
        override fun onDestroy() { calls += "destroy" }
    }

    @Test
    fun instanceSurvivesBranchChangesAndCannotBeShared() {
        Scene(SceneContext.SERVER).use { scene ->
            val owner = scene.create("entity")
            val probe = Probe()
            val id = owner.attach(probe, enabled = false, persistent = false)
            assertEquals(listOf("awake"), probe.calls)
            assertSame(owner, probe.owner)
            assertEquals(id, probe.componentId)
            owner.setComponentEnabled(id, true)
            assertFailsWith<IllegalStateException> { scene.create("other").attach(probe, persistent = false) }
            assertTrue(probe.isActive)
            owner.persistedEnabled = false
            owner.persistedEnabled = true
            owner.detach(id)
            assertFalse(probe.isActive)
            assertEquals(listOf("awake", "enable", "disable", "enable", "disable", "destroy"), probe.calls)
            assertFailsWith<IllegalStateException> { owner.attach(probe, persistent = false) }
        }
    }
}
