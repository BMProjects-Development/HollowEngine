package ru.hollowhorizon.hollowengine.common.scripting.nodes

import kotlinx.coroutines.*
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.*
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.api.Local
import ru.hollowhorizon.hollowengine.api.Persistent
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneFieldSync
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.ScriptContext
import ru.hollowhorizon.hollowengine.common.scripting.ScriptFailedEvent
import ru.hollowhorizon.hollowengine.common.scripting.ScriptStartedEvent
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptId
import kotlin.test.*

class SceneNodeScriptTest {
    @RequiresExtension(ComponentOwner::class)
    class Wallet(path: String, binding: NodeBinding) : NodeScript(path, binding) {
        @Persistent @Syncable @SerialName("balance") var money = 0
        @Persistent var reputation = 1
        @Syncable var visible = true
        var greeting = "Welcome"
        @Local val changes = mutableListOf<String>()
        @Local val starts = mutableListOf<Int>()
        @Local var stops = 0
        @Local var saves = 0
        @Local var token = "private"

        override fun onChanged(paths: Set<SchemaPath>) {
            changes += paths.flatMap { it.keys }
        }

        init {
            onStart { starts += money }
            onStop { stops++ }
            onSave {
                saves++
                it.tag.putString("token", token)
            }
            onLoad { token = it.tag.getString("token") }
        }
    }

    @RequiresExtension(SceneObject::class)
    class Broken(path: String, binding: NodeBinding) : NodeScript(path, binding)

    class Editable(path: String, binding: NodeBinding) : NodeScript(path, binding) {
        var mode by editor.property(restart = true) { "idle" }
        @Local var initial = ""
        init {
            onStart { initial = mode }
        }
    }

    private val program = TestNodeProgram(ScriptId("pack", "wallet.node.kts"), Wallet::class, construct = ::Wallet)
    private val scriptId = program.id
    private val path = program.id.qualified
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val client = object : SceneContext { override val side = LogicalSide.CLIENT }

    private fun scene(context: SceneContext = SceneContext.SERVER) = Scene(context).apply {
        setExtension(CoroutineScope::class, scope)
    }

    private fun ComponentOwner.wallet() = components.values.filterIsInstance<Wallet>().single()

    @BeforeTest
    fun setup() {
        program.publish()
    }

    @AfterTest
    fun cleanup() {
        scope.cancel()
        program.close()
    }

    @Test
    fun branchPauseRetainsFieldsAndRestartsHandlersWithoutReplayingTheEntry() {
        val entries = mutableListOf<String?>()
        ScriptStartedEvent.register { if (it.id == program.id) entries += it.entry }.use {
            val wallet = scene().use { scene ->
                val branch = scene.create("arm")
                val leaf = branch.create("hand")
                assertTrue(NodeScriptRuntime.attach(leaf, scriptId, entry = "patrol"))
                assertFalse(NodeScriptRuntime.attach(leaf, scriptId))
                assertEquals(setOf(path), NodeScriptRuntime.paths(leaf))
                val original = leaf.wallet()
                val job = original.coroutineContext.job
                original.money = 7
                branch.enabled = false
                assertTrue(job.isCompleted)
                assertEquals(1, original.stops)
                branch.enabled = true
                assertSame(original, leaf.wallet())
                assertNotSame(job, original.coroutineContext.job)
                assertTrue(original.coroutineContext.job.isActive)
                assertEquals(0, original.saves)
                assertEquals(listOf(0, 7), original.starts)
                original
            }
            assertEquals(2, wallet.stops)
            assertEquals(listOf("patrol", null), entries)
        }
    }

    @RequiresExtension(SceneObject::class)
    class Observer(path: String, binding: NodeBinding) : NodeScript(path, binding) {
        @Local val listeners = mutableListOf<() -> Unit>()
        @Local var calls = 0

        init {
            subscribeWhileActive {
                val listener: () -> Unit = { calls++ }
                listeners += listener
                AutoCloseable { listeners.remove(listener) }
            }
            onStart { listeners.single().invoke() }
        }
    }

    @Test
    fun subscriptionsSurviveStartCompletionAndFollowEachActivation() {
        val id = ScriptId("pack", "observer.node.kts")
        TestNodeProgram(id, Observer::class, construct = ::Observer).use { observer ->
            observer.publish()
            val script = scene().use { scene ->
                val branch = scene.create("stage")
                assertTrue(NodeScriptRuntime.attach(branch, id))
                val script = branch.components.values.filterIsInstance<Observer>().single()
                assertEquals(1, script.calls)
                script.listeners.single().invoke()
                assertEquals(2, script.calls)
                branch.enabled = false
                assertTrue(script.listeners.isEmpty())
                branch.enabled = true
                script.listeners.single().invoke()
                assertEquals(4, script.calls)
                script
            }
            assertTrue(script.listeners.isEmpty())
        }
    }

    @Test
    fun failedConstructionLeavesNoComponentOrLiveJobAndDisableIsReversible() {
        val id = ScriptId("pack", "broken.node.kts")
        lateinit var failedJob: Job
        TestNodeProgram(id, Broken::class) { _, binding ->
            failedJob = binding.scope.coroutineContext.job
            error("Broken initializer")
        }.use { broken ->
            scene().use { scene ->
                val root = scene.create("root")
                broken.publish()
                val failed = mutableListOf<ScriptId>()
                ScriptFailedEvent.register { failed += it.id }.use {
                    assertFalse(NodeScriptRuntime.attach(root, id))
                }
                assertEquals(listOf(id), failed)
                assertTrue(root.components.isEmpty())
                assertTrue(failedJob.isCancelled)
                assertTrue(NodeScriptRuntime.attach(root, scriptId))
                val original = root.wallet()
                original.money = 3
                root.setComponentEnabled(original.componentId, false)
                root.setComponentEnabled(original.componentId, true)
                assertEquals(listOf(0, 3), original.starts)
                assertTrue(NodeScriptRuntime.detach(root, scriptId))
                assertTrue(root.components.isEmpty())
                assertEquals(2, original.stops)
                assertFailsWith<IllegalStateException> { original.money++ }
            }
        }
    }

    @Test
    fun placementRestoresPersistentFieldsAndCustomStateBeforeOnStart() {
        val config = ComponentConfig(checkNotNull(NodeTypes.lookup(path)))
        TestScenePrefab(config).use { fixture ->
            val saved = scene().use { scene ->
                val owner = scene.create("seller")
                owner.setSceneSource(fixture.source)
                val wallet = owner.wallet()
                wallet.money = 13
                assertEquals(listOf("balance"), wallet.changes)
                wallet.reputation = 7
                wallet.token = "saved"
                wallet.visible = false
                assertNotNull(SceneWorldData.write(owner))
            }
            scene().use { scene ->
                val owner = scene.create("seller")
                SceneWorldData.apply(owner, saved)
                val wallet = assertIs<Wallet>(owner.component(fixture.componentId))
                assertEquals(listOf(13), wallet.starts)
                assertEquals(7, wallet.reputation)
                assertEquals("saved", wallet.token)
                assertTrue(wallet.visible)
            }
        }
    }

    @Test
    fun editorAndNetworkUseOneComponentAndOnlySyncedFieldsReachTheClient() {
        scene().use { server ->
            val owner = server.create("seller")
            val queue = SceneFieldSync()
            server.onChanged.register { queue.record(it) }
            assertTrue(NodeScriptRuntime.attach(owner, scriptId))
            val wallet = owner.wallet()
            val id = wallet.componentId
            val info = NodeScriptRuntime.editors(owner).single()
            assertEquals(path, info.path)
            assertEquals(setOf("balance", "reputation", "visible", "greeting"), Json.parseToJsonElement(info.values).jsonObject.keys)
            assertTrue(NodeScriptRuntime.applyEditorValues(owner, path, buildJsonObject { put("balance", 15) }))
            assertSame(wallet, owner.wallet())
            assertEquals(15, wallet.money)
            wallet.reputation = 7
            wallet.visible = false
            wallet.greeting = "Hello"
            scene(client).use { local ->
                val mirror = local.create("seller")
                val baseline = assertNotNull(queue.drain(owner))
                assertNull(baseline.nodes)
                val added = baseline.components.single()
                assertEquals(id, added.id)
                val record = assertNotNull(added.state)
                assertEquals(program.key.toString(), record.getString("type"))
                assertEquals(setOf("balance", "visible"), record.getCompound("data").allKeys)
                assertFalse(record.contains("state"))
                baseline.applyTo(mirror)
                val copy = assertIs<Wallet>(mirror.component(id))
                assertEquals(listOf(15), copy.starts)
                assertFalse(copy.visible)
                assertEquals(1, copy.reputation)
                assertEquals("Welcome", copy.greeting)
                wallet.reputation++
                assertFalse(queue.pending)
                wallet.money++
                val delta = assertNotNull(queue.drain(owner))
                assertNull(delta.nodes)
                assertEquals(setOf("balance"), delta.fields.single().fields.allKeys)
                delta.applyTo(mirror)
                assertSame(copy, mirror.component(id))
                assertEquals(16, copy.money)
                owner.detach(id)
                assertNotNull(queue.drain(owner)).applyTo(mirror)
                assertNull(mirror.component(id))
                assertEquals(1, copy.stops)
            }
        }
    }

    @Test
    fun transferRestoresTwoOwnersIndependentlyAndPrefabOmitsCustomState() {
        val saves = scene().use { scene ->
            listOf(3, 8).map { balance ->
                val owner = scene.create("seller$balance")
                assertTrue(NodeScriptRuntime.attach(owner, scriptId))
                owner.wallet().money = balance
                owner.wallet().token = "token$balance"
                val prefab = ScenePrefab.branch(owner)
                val op = prefab.ops.filterIsInstance<PrefabOp.SetComponent>().single()
                assertEquals(program.key.toString(), op.component.getString("type"))
                assertFalse(op.component.contains("state"))
                balance to ScenePrefab.branch(owner, ComponentProjection.TRANSFER)
            }
        }
        scene().use { scene ->
            for ((balance, saved) in saves.reversed()) {
                val owner = scene.create("restored$balance")
                PrefabOverrides.replace(owner, saved)
                val wallet = owner.wallet()
                assertEquals(listOf(balance), wallet.starts)
                assertEquals("token$balance", wallet.token)
            }
        }
    }

    @Test
    fun hostPublicationStartsSceneAndChildOnlyOnceAndSkipsRemovedScripts() {
        val host = object : SceneContext by SceneContext.SERVER {
            override var scriptHostReady = false
        }
        scene(host).use { scene ->
            val child = scene.create("host")
            val removed = scene.create("removed")
            for (owner in listOf(scene, child, removed)) {
                assertTrue(NodeScriptRuntime.attach(owner, scriptId))
                assertTrue(owner.wallet().starts.isEmpty())
            }
            val discarded = removed.wallet()
            removed.remove()
            child.wallet().money = 5
            NodeScriptRuntime.activatePending(scene)
            assertTrue(scene.wallet().starts.isEmpty())
            host.scriptHostReady = true
            repeat(2) { NodeScriptRuntime.activatePending(scene) }
            assertEquals(listOf(0), scene.wallet().starts)
            assertEquals(listOf(5), child.wallet().starts)
            assertTrue(discarded.starts.isEmpty())
            assertEquals(0, discarded.stops)
        }
    }

    @Test
    fun namespaceSuspensionStopsBothSidesAndReloadResumesOnlyActiveOwners() {
        scene().use { server ->
            scene(client).use { local ->
                assertTrue(NodeScriptRuntime.attach(server, scriptId))
                server.wallet().money = 4
                NodeScriptRuntime.attachLocal(local, scriptId)
                NodeScriptRuntime.suspendNamespace("other")
                assertEquals(0, server.wallet().stops)
                NodeScriptRuntime.suspendNamespace("pack")
                assertEquals(1, server.wallet().stops)
                assertEquals(1, local.wallet().stops)
                local.setComponentEnabled(local.wallet().componentId, false)
                repeat(2) {
                    NodeReplacement.refresh(LogicalSide.SERVER)
                    NodeReplacement.refresh(LogicalSide.CLIENT)
                }
                assertEquals(listOf(0, 4), server.wallet().starts)
                assertEquals(listOf(0), local.wallet().starts)
                local.setComponentEnabled(local.wallet().componentId, true)
                assertEquals(listOf(0, 0), local.wallet().starts)
            }
        }
    }

    @Test
    fun editorRestartReplacesTheInstanceAndRestoresDelegatesOnWorldLoad() {
        val id = ScriptId("pack", "editable.node.kts")
        TestNodeProgram(id, Editable::class, construct = ::Editable).use { editable ->
            editable.publish()
            val saved = scene().use { scene ->
                assertFalse(NodeScriptRuntime.attach(scene.create("wrongOwner"), id))
                assertTrue(NodeScriptRuntime.attach(scene, id))
                val original = assertIs<Editable>(scene.components.values.single())
                val values = buildJsonObject { put("mode", "alert") }
                assertTrue(NodeScriptRuntime.applyEditorValues(scene, id.qualified, values))
                val next = assertIs<Editable>(scene.component(original.componentId))
                assertNotSame(original, next)
                assertEquals("alert", next.initial)
                assertNotNull(SceneWorldData.write(scene))
            }
            scene().use { scene ->
                SceneWorldData.apply(scene, saved)
                assertEquals("alert", assertIs<Editable>(scene.components.values.single()).initial)
            }
        }
    }

    @Test
    fun unavailableNodeRetainsItsStateUntilComponentCleanupCanResolveIt() {
        val saved = scene().use { scene ->
            val owner = scene.create("shop")
            assertTrue(NodeScriptRuntime.attach(owner, scriptId))
            owner.wallet().money = 17
            owner.wallet().token = "retained"
            assertNotNull(SceneWorldData.write(owner))
        }
        program.close()
        scene().use { scene ->
            val owner = scene.create("shop")
            SceneWorldData.apply(owner, saved)
            assertTrue(owner.components.isEmpty())
            assertEquals(saved, SceneWorldData.write(owner))
            program.publish()
            SceneBindingCleanup.cleanup(scene)
            assertEquals(setOf(path), NodeScriptRuntime.paths(owner))
            assertEquals(listOf(17), owner.wallet().starts)
            assertEquals("retained", owner.wallet().token)
        }
    }

    @Test
    fun explicitStartPublishesTheCompiledProgramAndRestoresTheSuppliedTag() {
        program.close()
        val tag = CompoundTag().apply { putString("token", "custom") }
        scene().use { scene ->
            assertTrue(NodeScriptRuntime.start(scene, scriptId, tag, compiled = program))
            assertEquals("custom", scene.wallet().token)
            assertEquals(program.key, ComponentRegistry.idFor(scene.wallet()::class))
        }
    }

    @Test
    fun restartWaitsForCleanupAndReportsExecutionTransitions() {
        scene().use { scene ->
            var notifications = 0
            NodeScriptRuntime.onExecutionChanged(scene) { notifications++ }
            assertTrue(NodeScriptRuntime.start(scene, scriptId, entry = "boot"))
            val original = scene.wallet()
            val hold = CompletableDeferred<Unit>()
            original.launch {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { hold.await() }
                }
            }
            assertTrue(notifications > 0)
            assertTrue(NodeScriptRuntime.start(scene, scriptId))
            val superseded = scene.wallet()
            assertTrue(NodeScriptRuntime.start(scene, scriptId))
            val replacement = scene.wallet()
            assertTrue(superseded.starts.isEmpty())
            assertEquals(0, superseded.stops)
            assertNotSame(original, replacement)
            assertTrue(replacement.starts.isEmpty())
            assertTrue(NodeScriptRuntime.isStopping(scene, path))
            assertTrue(NodeScriptRuntime.isStarting(scene, path))
            assertTrue(NodeScriptRuntime.contains(scene, path))
            assertEquals(setOf(path), NodeScriptRuntime.executionPaths(scene))
            hold.complete(Unit)
            assertEquals(1, original.stops)
            assertEquals(listOf(0), replacement.starts)
            assertFalse(NodeScriptRuntime.isStopping(scene, path))
            assertFalse(NodeScriptRuntime.isStarting(scene, path))
        }
    }

    @Test
    fun scriptContextAttachesUnqualifiedPathsInOwnerNamespaceAndPersistsWithFullKey() {
        val saved = scene().use { scene ->
            val owner = scene.create("story-npc")
            with(ScriptContext.forNamespace("pack")) {
                assertTrue(NodeScriptRuntime.attach(owner, "scripts/wallet.node.kts"))
            }
            val wallet = owner.wallet()
            assertEquals(scriptId, wallet.scriptId)
            wallet.money = 29
            assertNotNull(SceneWorldData.write(owner))
        }
        scene().use { scene ->
            val owner = scene.create("story-npc")
            SceneWorldData.apply(owner, saved)
            val restored = owner.wallet()
            assertEquals(scriptId, restored.scriptId)
            assertEquals(listOf(29), restored.starts)
        }
    }
}
