package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import ru.hollowhorizon.hollowengine.bridge.client.LinkedShaderProgram
import ru.hollowhorizon.hollowengine.bridge.client.ShaderBindingHolder
import kotlin.test.*

class LinkedShaderProgramTest {
    private class Host(val program: Int) : ShaderBindingHolder {
        var update: Runnable? = null
        override fun `hollowengine$setBindings`(bindings: Runnable?) { update = bindings }
    }

    @Test
    fun replacementCommitsOnlyAfterInterfaceConstruction() {
        val released = mutableListOf<Int>()
        val update = Runnable {}
        val host = LinkedShaderProgram(2, update).createHost("chunk", 1, {
            assertTrue(released.isEmpty())
            Host(it)
        }, { released += it })

        assertEquals(2, host.program)
        assertSame(update, host.update)
        assertEquals(listOf(1), released)
    }

    @Test
    fun missingRequiredUniformRetainsTheOriginalWithoutNewBindings() {
        val attempted = mutableListOf<Int>()
        val released = mutableListOf<Int>()
        val host = LinkedShaderProgram(2, Runnable {}).createHost("chunk", 1, {
            attempted += it
            if (it == 2) throw NullPointerException("Missing u_LightTex")
            assertFalse(1 in released)
            Host(it)
        }, { released += it })

        assertEquals(listOf(2, 1), attempted)
        assertEquals(1, host.program)
        assertNull(host.update)
        assertEquals(listOf(2), released)
    }

    @Test
    fun bothInterfacesFailingReleasesBothProgramsAndPropagatesTheHostError() {
        val released = mutableListOf<Int>()
        val error = assertFailsWith<IllegalStateException> {
            LinkedShaderProgram(2, null).createHost<Host>("chunk", 1, {
                error("Rejected $it")
            }, { released += it })
        }
        assertEquals("Rejected 1", error.message)
        assertEquals(listOf(1, 2), released.sorted())
    }

    @Test
    fun bindingOnlyPatchHasOneOwnerAndNeverRetriesTheSameHandle() {
        val update = Runnable {}
        val patch = LinkedShaderProgram(1, update)
        val released = mutableListOf<Int>()
        val host = patch.createHost("chunk", 1, ::Host) { released += it }
        assertTrue(released.isEmpty())
        assertSame(update, host.update)

        var calls = 0
        assertFailsWith<IllegalStateException> {
            patch.createHost<Host>("chunk", 1, {
                calls++
                error("Missing original uniform")
            }, { released += it })
        }
        assertEquals(1, calls)
        assertEquals(listOf(1), released)
    }
}
