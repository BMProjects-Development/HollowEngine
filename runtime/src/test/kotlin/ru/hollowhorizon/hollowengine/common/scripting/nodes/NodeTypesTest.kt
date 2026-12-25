package ru.hollowhorizon.hollowengine.common.scripting.nodes

import kotlinx.coroutines.*
import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.common.scripting.cache.ScriptCache
import ru.hollowhorizon.hollowengine.common.scripting.cache.ScriptFingerprint.Fingerprint
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scripting.compiling.loadKotlinCompiledScriptFromJar
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptId
import java.io.File
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import kotlin.test.*

class NodeTypesTest {
    class Original(path: String, binding: NodeBinding) : NodeScript(path, binding)
    class Revision(path: String, binding: NodeBinding) : NodeScript(path, binding)

    private val id = ScriptId("pack", "reload.node.kts")
    private val old = Fingerprint("old", "old-layout", "runtime")
    private val changed = Fingerprint("new", "new-layout", "runtime")
    private val program = TestNodeProgram(id, Original::class, old, construct = ::Original)
    private val revision = TestNodeProgram(id, Revision::class, changed, construct = ::Revision)
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @AfterTest
    fun cleanup() {
        scope.cancel()
        program.close()
    }

    private fun scene() = Scene(SceneContext.SERVER).apply {
        setExtension(CoroutineScope::class, scope)
        assertTrue(NodeScriptRuntime.attach(this, id.qualified))
    }

    @Test
    fun unchangedTypesReuseTheProgramAndExistingInstances() {
        val type = program.publish()
        scene().use { scene ->
            val original = scene.components.values.single()
            assertSame(type.factory, NodeTypes.publish(id, old) { error("Unexpected compilation") })
            NodeReplacement.refresh(LogicalSide.SERVER)
            assertSame(original, scene.components.values.single())
        }
    }

    @Test
    fun allOwnersUseOneCompilationOfTheNewRevision() {
        program.publish()
        scene().use { first ->
            scene().use { second ->
                var compilations = 0
                repeat(2) {
                    NodeTypes.publish(id, changed) {
                        compilations++
                        revision
                    }
                    NodeReplacement.refresh(LogicalSide.SERVER)
                }
                assertEquals(1, compilations)
                val a = assertIs<Revision>(first.components.values.single())
                val b = assertIs<Revision>(second.components.values.single())
                assertNotSame(a, b)
                assertSame(first, a.owner)
                assertSame(second, b.owner)
            }
        }
    }

    @Test
    fun failedCompilationKeepsTheRunningNodeAndCanBeRetried() {
        val type = program.publish()
        scene().use { scene ->
            val original = assertIs<Original>(scene.components.values.single())
            assertFailsWith<IllegalStateException> { NodeTypes.publish(id, changed) { error("Invalid script") } }
            assertSame(type, NodeTypes.lookup(id.qualified))
            NodeReplacement.refresh(LogicalSide.SERVER)
            assertSame(original, scene.components.values.single())
            assertTrue(original.isActive)
            revision.publish()
            NodeReplacement.refresh(LogicalSide.SERVER)
            assertIs<Revision>(scene.components.values.single())
        }
    }

    @Test
    fun staleBytecodeAndMismatchedReceiversCannotReplaceThePublishedSchema() {
        val type = program.publish()
        assertFailsWith<IllegalArgumentException> { NodeTypes.publish(id, changed) { program } }
        val invalid = TestNodeProgram(id, Revision::class, changed, implicitReceiverCount = 1, construct = ::Revision)
        assertFailsWith<IllegalArgumentException> { NodeTypes.publish(id, changed) { invalid } }
        assertSame(type, NodeTypes.lookup(id.qualified))
    }

    @Test
    fun missingTypePausesTheNodeUntilTheRegistryRecovers() {
        program.publish()
        scene().use { scene ->
            val original = assertIs<Original>(scene.components.values.single())
            program.close()
            NodeReplacement.refresh(LogicalSide.SERVER)
            assertFalse(original.coroutineContext.job.isActive)
            assertSame(original, scene.component(original.componentId))
            program.publish()
            NodeReplacement.refresh(LogicalSide.SERVER)
            assertTrue(original.coroutineContext.job.isActive)
            assertSame(original, scene.component(original.componentId))
        }
    }

    @Test
    fun `jar loading remembers the bytecode fingerprint even when sources change`(@TempDir root: File) {
        val file = root.resolve("node.jar")
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            mainAttributes[Attributes.Name.MAIN_CLASS] = "TestNode"
            ScriptCache.stamp(mainAttributes, old)
        }
        JarOutputStream(file.outputStream(), manifest).use { }
        val loaded = file.loadKotlinCompiledScriptFromJar()
        assertEquals(old, loaded.fingerprint)

        ScriptCache.stamp(manifest.mainAttributes, changed)
        JarOutputStream(file.outputStream(), manifest).use { }
        assertEquals(old, loaded.fingerprint)
        assertEquals(changed, file.loadKotlinCompiledScriptFromJar().fingerprint)
    }
}
