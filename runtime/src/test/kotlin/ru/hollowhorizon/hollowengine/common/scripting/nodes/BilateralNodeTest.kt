package ru.hollowhorizon.hollowengine.common.scripting.nodes

import kotlinx.coroutines.*
import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.api.Local
import ru.hollowhorizon.hollowengine.api.Persistent
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneFieldSync
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.compiling.CompiledScript
import ru.hollowhorizon.hollowengine.common.scripting.compiling.ScriptResult
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptId
import java.util.UUID
import kotlin.reflect.KClass
import kotlin.script.experimental.api.ScriptEvaluationConfiguration
import kotlin.script.experimental.api.constructorArgs
import kotlin.test.*

class BilateralNodeTest {
    class Counter(path: String, binding: NodeBinding) : NodeScript(path, binding) {
        @Persistent @Syncable @SerialName("count") var value = 2
        @Persistent var secret = "local"
        @Local var calls = 0
        @Local var stopDelta = 0
        init {
            binding.onStop { value += stopDelta }
            onStartHandlers += { calls++ }
        }
    }

    class Revised(path: String, binding: NodeBinding) : NodeScript(path, binding) {
        var introduced = 99
        @Syncable @SerialName("count") var renamed = 3
        @Local var calls = 0
        init { onStartHandlers += { calls++ } }
    }

    class Empty(path: String, binding: NodeBinding) : NodeScript(path, binding)

    private val id = ScriptId("test", "counter.node.kts")
    private val key = NodeTypes.key(id)
    private val uuid = UUID.randomUUID()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val client = object : SceneContext { override val side = LogicalSide.CLIENT }

    private fun publish(type: KClass<out NodeScript>, version: String = "v1"): ComponentType<*> {
        val program = object : CompiledScript {
            override val type = type
            override val implicitReceiverCount = 0
            override val name = id.path
            override val isClientSide = false
            @Suppress("UNCHECKED_CAST")
            override fun <T> execute(body: ScriptEvaluationConfiguration.Builder.() -> Unit): Result<T> {
                val params = ScriptEvaluationConfiguration(body = body)[ScriptEvaluationConfiguration.constructorArgs]!!
                val binding = params[1] as NodeBinding
                val instance = when (type) {
                    Counter::class -> Counter(name, binding)
                    Revised::class -> Revised(name, binding)
                    else -> Empty(name, binding)
                }
                return Result.success(instance as T)
            }
            override fun evaluate(body: ScriptEvaluationConfiguration.Builder.() -> Unit): Result<ScriptResult> = error("unused")
        }
        @Suppress("UNCHECKED_CAST")
        return ComponentRegistry.publish(key, type as KClass<NodeScript>, NodeFactory(id, program, version))
    }

    @AfterTest
    fun cleanup() {
        scope.cancel()
        ComponentRegistry.unregister(key)
    }

    private fun scene(context: SceneContext) = Scene(context).apply { setExtension(CoroutineScope::class, scope) }

    @Test
    fun independentInstancesReceiveOnlyPublishedFields() {
        val type = publish(Counter::class)
        scene(SceneContext.SERVER).use { server ->
            scene(client).use { local ->
                val sync = SceneFieldSync()
                server.onChanged.register { sync.record(it) }
                val counter = type.create(server, uuid) as Counter
                counter.secret = "private"
                server.attach(counter, uuid)
                val snapshot = assertNotNull(sync.drain(server))
                assertFalse(snapshot.sceneComponents.toString().contains("private"))
                snapshot.applyTo(local)
                val copy = assertIs<Counter>(local.component(uuid))
                assertNotSame(counter, copy)
                assertEquals(LogicalSide.CLIENT, copy.side)
                assertEquals(1, copy.calls)
                assertEquals("local", copy.secret)
                copy.value = 25
                assertEquals(2, counter.value)
                counter.value = 6
                assertNotNull(sync.drain(server)).applyTo(local)
                assertEquals(6, copy.value)
                copy.value = 12
                sync.baseline(server).applyTo(local)
                assertSame(copy, local.component(uuid))
                assertEquals(6, copy.value)
                assertEquals(1, copy.calls)
                val nextType = publish(Revised::class, "v2")
                val updated = snapshot.sceneComponents.getCompound(uuid.toString())
                updated.putString("version", nextType.factory!!.version)
                publish(Counter::class)
                snapshot.applyTo(local)
                assertNull(local.component(uuid))
                publish(Revised::class, "v2")
                assertNotNull(local.extensionOrNull<NodeReplicas>()).restore(local)
                assertEquals(2, assertIs<Revised>(local.component(uuid)).renamed)
            }
        }
    }

    @Test
    fun savedNodeRestoresOnlyPersistentFieldsOnTheSameBinding() {
        val type = publish(Counter::class)
        val saved = scene(SceneContext.SERVER).use { server ->
            val counter = type.create(server, uuid) as Counter
            server.attach(counter, uuid)
            counter.value = 83
            counter.secret = "saved"
            counter.calls = 90
            assertNotNull(SceneWorldData.write(server))
        }
        scene(SceneContext.SERVER).use { server ->
            SceneWorldData.apply(server, saved)
            val restored = assertIs<Counter>(server.component(uuid))
            assertEquals(83, restored.value)
            assertEquals("saved", restored.secret)
            assertEquals(1, restored.calls)
            assertSame(server, restored.owner)
        }
    }

    @Test
    fun emptyNodeIsStillReplicatedAndLocalBindingsStayLocal() {
        val type = publish(Empty::class)
        scene(SceneContext.SERVER).use { server ->
            scene(client).use { local ->
                server.attach(type.create(server, uuid), uuid)
                SceneFieldSync().baseline(server).applyTo(local)
                assertIs<Empty>(local.component(uuid))
                server.detach(uuid)
                SceneFieldSync().baseline(server).applyTo(local)
                assertNull(local.component(uuid))
                local.attachLocal(type.create(local, uuid), uuid)
                SceneFieldSync().baseline(server).applyTo(local)
                assertIs<Empty>(local.component(uuid))
            }
        }
    }

    @Test
    fun replacementWaitsForFinalWritesAndCancelsOldHandlers() {
        val type = publish(Counter::class)
        scene(SceneContext.SERVER).use { server ->
            val counter = type.create(server, uuid) as Counter
            server.attach(counter, uuid)
            counter.stopDelta = 10
            val stopped = CompletableDeferred<Unit>()
            counter.launch {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { stopped.await() }
                }
            }
            val revision = publish(Revised::class, "v2")
            NodeReplacement.replace(counter, revision)
            assertSame(counter, server.component(uuid))
            stopped.complete(Unit)
            val next = assertIs<Revised>(server.component(uuid))
            assertEquals(12, next.renamed)
            assertEquals(1, next.calls)
        }
    }

    @Test
    fun pausedReplacementMigratesBySerialNameAndKeepsLocalDefaults() {
        val type = publish(Counter::class)
        scene(SceneContext.SERVER).use { server ->
            val counter = type.create(server, uuid) as Counter
            server.attach(counter, uuid)
            counter.value = 42
            server.setComponentEnabled(uuid, false)
            val revision = publish(Revised::class, "v2")
            NodeReplacement.replace(counter, revision)
            val next = assertIs<Revised>(server.component(uuid))
            assertEquals(42, next.renamed)
            assertEquals(99, next.introduced)
            assertEquals(0, next.calls)
            assertFalse(server.componentEnabled(uuid))
            server.setComponentEnabled(uuid, true)
            assertEquals(1, next.calls)
        }
    }
}
