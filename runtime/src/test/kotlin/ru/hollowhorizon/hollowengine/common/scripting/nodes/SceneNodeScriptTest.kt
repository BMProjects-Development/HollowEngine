package ru.hollowhorizon.hollowengine.common.scripting.nodes

import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneSyncUpdate
import kotlinx.coroutines.*
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.MinecraftServer
import ru.hollowhorizon.hollowengine.api.Local
import ru.hollowhorizon.hollowengine.api.Persistent
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.common.attachments.editor.ScriptEditorInfo
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneFieldSync
import ru.hollowhorizon.hollowengine.common.attachments.sync.syncedScriptFields
import ru.hollowhorizon.hollowengine.common.coroutines.SingleThreadDispatcher
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.cache.ScriptFingerprint.Fingerprint
import ru.hollowhorizon.hollowengine.common.scripting.compiling.CompiledScript
import ru.hollowhorizon.hollowengine.common.scripting.compiling.ScriptResult
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass
import kotlin.script.experimental.api.ScriptEvaluationConfiguration
import kotlin.test.*

class SceneNodeScriptTest {
    private val nodeScriptTypeId = "hollowengine:node_script".rl

    class Wallet(path: String, binding: NodeBinding) : NodeScript(path, binding) {
        @Persistent
        @Syncable
        @SerialName("balance")
        var money = 0
        @Persistent
        var reputation = 1
        @Syncable
        var visible = true
        var greeting = "Welcome"
        @Local
        private val token = "private"
        @Local val changes = mutableListOf<String>()

        override fun onChanged(paths: Set<SchemaPath>) {
            changes += paths.flatMap { it.keys }
        }

        init {
            binding.onStop { money++ }
            onSaveHandlers += {
                it.tag.putString("token", token)
                it.tag.putInt("beforeStop", money)
            }
        }
    }

    private class FakeHandle(
        parentScope: CoroutineScope,
        private val dispatcher: SingleThreadDispatcher,
        val canonicalPath: String,
        initialSaved: CompoundTag,
        override val fingerprint: Fingerprint?,
        val events: MutableList<String>,
        override val receiverCount: Int = 2,
        val holdCleanup: CountDownLatch? = null,
    ) : RunningNodeHandle {
        override var job: Job = SupervisorJob(parentScope.coroutineContext[Job])
        private var stop = NodeStop(job, dispatcher) { }
        override val stopCompletion: CompletableJob get() = stop.completion
        private var counter = initialSaved.getCompound("extras").getInt("counter")
        private var setting = initialSaved.getCompound("extras").getString("setting").ifEmpty { "default" }
        private val sectionValue = initialSaved.getCompound("sections").getString("custom").ifEmpty { "sec-init" }

        init {
            events += "start:$canonicalPath:$counter:$setting"
            stop.add {
                events += "stop:$canonicalPath"
            }
            if (holdCleanup != null) {
                CoroutineScope(job + Dispatchers.Default).launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) { holdCleanup.await() }
                    }
                }
            }
        }

        override fun pause() {
            events += "pause:$canonicalPath"
        }

        override fun resume(parentScope: CoroutineScope) {
            check(stopCompletion.isCompleted)
            job = SupervisorJob(parentScope.coroutineContext.job)
            stop = NodeStop(job, dispatcher) {}
            stop.add { events += "stop:$canonicalPath" }
            events += "resume:$canonicalPath:$counter:$setting"
        }

        override fun destroy() {
            stopCompletion.invokeOnCompletion { events += "destroy:$canonicalPath" }
        }

        fun increment(delta: Int = 1) {
            counter += delta
        }

        override fun persist(): CompoundTag {
            events += "save:$canonicalPath:$counter"
            return CompoundTag().apply {
                put("extras", CompoundTag().apply {
                    putInt("counter", counter)
                    putString("setting", setting)
                })
                put("sections", CompoundTag().apply {
                    putString("custom", "$sectionValue:$counter")
                })
            }
        }

        override fun describeEditor(): ScriptEditorInfo = ScriptEditorInfo(
            path = canonicalPath,
            name = "Test Script",
            values = """{"setting":"$setting"}""",
        )

        override fun applyEditorValues(values: JsonObject): Boolean {
            val next = (values["setting"] as? JsonPrimitive)?.content ?: return false
            if (next == setting) return false
            setting = next
            return true
        }
    }

    private class TestExecutor(
        private val dispatcher: SingleThreadDispatcher,
    ) : NodeScriptExecutor {
        val unavailableNamespaces = HashSet<String>()
        var createNode: ((ComponentOwner, UUID, String) -> NodeScript)? = null
        val rejectedPaths = HashSet<String>()
        var hostReady = true
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val events = mutableListOf<String>()
        val handles = mutableListOf<FakeHandle>()
        var nextFingerprint: Fingerprint? = Fingerprint("v1", "layout", "rt")
        var holdNextCleanup: CountDownLatch? = null

        override fun isAvailable(canonicalPath: String): Boolean {
            val ns = canonicalPath.substringBefore(':', "")
            return ns !in unavailableNamespaces
        }

        override fun isHostReady(owner: ComponentOwner): Boolean = hostReady

        override fun parentScope(owner: ComponentOwner): CoroutineScope = scope

        override fun server(owner: ComponentOwner): MinecraftServer? = null

        override fun start(
            owner: ComponentOwner,
            componentId: UUID,
            canonicalPath: String,
            saved: CompoundTag,
            entry: String?,
            compiled: CompiledScript?,
        ): RunningNodeHandle? {
            createNode?.let { create ->
                val node = create(owner, componentId, canonicalPath)
                node.restoreFields(saved)
                node.awake()
                node.enableComponent()
                return DefaultRunningNodeHandle(node, 2)
            }
            if (canonicalPath in rejectedPaths) {
                events += "reject:$canonicalPath"
                return null
            }
            val hold = holdNextCleanup
            holdNextCleanup = null
            return FakeHandle(
                parentScope = scope,
                dispatcher = dispatcher,
                canonicalPath = canonicalPath,
                initialSaved = saved,
                fingerprint = compiled?.fingerprint ?: nextFingerprint,
                events = events,
                receiverCount = if (owner is Scene) 1 else 2,
                holdCleanup = hold,
            ).also { handle ->
                entry?.let { events += "entry:$it" }
                handles += handle
            }
        }

        fun close() {
            scope.cancel()
        }
    }

    private class FakeProgram(
        override val fingerprint: Fingerprint,
        override val implicitReceiverCount: Int = 2,
    ) : CompiledScript {
        override val name = "test"
        override val type: KClass<*> = NodeScript::class
        override val isClientSide = false

        override fun <T> execute(body: ScriptEvaluationConfiguration.Builder.() -> Unit): Result<T> =
            error("Must not execute directly")

        override fun evaluate(body: ScriptEvaluationConfiguration.Builder.() -> Unit): Result<ScriptResult> =
            error("Must not execute directly")
    }

    private lateinit var dispatcher: SingleThreadDispatcher
    private lateinit var executor: TestExecutor

    private fun newScene(): Scene = Scene(SceneContext.SERVER).apply {
        setExtension(NodeScriptExecutor::class, executor)
        setExtension(CoroutineScope::class, executor.scope)
    }

    @BeforeTest
    fun setUp() {
        ComponentRegistry.registerAnnotated(NodeScriptComponent::class.java)
        dispatcher = SingleThreadDispatcher("node-script-test", Thread.currentThread())
        executor = TestExecutor(dispatcher)
    }

    @AfterTest
    fun tearDown() {
        executor.close()
        dispatcher.shutdown()
        ComponentRegistry.unregister(nodeScriptTypeId)
    }

    @Test
    fun `attach on root and child pauses on branch disable and resumes with saved state`() {
        newScene().use { scene ->
            val root = scene.create("root")
            val branch = root.create("arm")
            val leaf = branch.create("hand")

            assertTrue(NodeScriptRuntime.attach(leaf, "pack:ai/guard.node.kts", entry = "patrol"))
            assertFalse(NodeScriptRuntime.attach(leaf, "pack:ai/guard.node.kts"))
            assertEquals(setOf("pack:ai/guard.node.kts"), NodeScriptRuntime.paths(leaf))
            assertTrue("entry:patrol" in executor.events)
            assertEquals(1, executor.handles.size)

            val original = executor.handles.single()
            val firstJob = original.job
            original.increment(7)

            branch.enabled = false
            dispatcher.runTasks()
            assertTrue("stop:pack:ai/guard.node.kts" in executor.events)

            branch.enabled = true
            dispatcher.runTasks()
            assertSame(original, executor.handles.single())
            assertNotSame(firstJob, original.job)
            assertTrue(firstJob.isCompleted && original.job.isActive)
            assertFalse(executor.events.any { it.startsWith("save:") })
            assertTrue("resume:pack:ai/guard.node.kts:7:default" in executor.events)
        }
        dispatcher.runTasks()
        assertEquals(2, executor.events.count { it == "stop:pack:ai/guard.node.kts" })
    }

    @Test
    fun `component disable resumes with state and rejected attach rolls back cleanly`() {
        executor.rejectedPaths += "pack:bad/script.node.kts"
        newScene().use { scene ->
            val root = scene.create("root")
            assertFalse(NodeScriptRuntime.attach(root, "pack:bad/script.node.kts"))
            assertTrue(root.components.isEmpty())

            val id = root.attach(NodeScriptComponent("pack:good.node.kts"))
            executor.handles.single().increment(3)

            root.setComponentEnabled(id, false)
            dispatcher.runTasks()
            root.setComponentEnabled(id, true)
            dispatcher.runTasks()

            assertTrue("resume:pack:good.node.kts:3:default" in executor.events)
            assertTrue(NodeScriptRuntime.detach(root, "pack:good.node.kts"))
            dispatcher.runTasks()
            assertTrue(root.components.isEmpty())
            assertEquals(2, executor.events.count { it == "pause:pack:good.node.kts" })
            assertEquals(2, executor.events.count { it == "stop:pack:good.node.kts" })
        }
    }

    @Test
    fun `tree persistence captures live state while syncOnly omits and preserves server scripts`() {
        val fullSaved: ScenePrefab
        val syncOnlyData: SceneSyncUpdate
        newScene().use { scene ->
            val root = scene.create("root")
            val child = root.create("turret")
            val scriptId = child.attach(NodeScriptComponent("pack:turret.node.kts"))
            executor.handles.single().increment(11)

            fullSaved = ScenePrefab.branch(root, ComponentProjection.TRANSFER)
            syncOnlyData = SceneFieldSync().baseline(root)

            // Sync-only payload must never expose NodeScriptComponent to clients or accept overwrites from sync packets.
            assertFalse(syncOnlyData.nodes.orEmpty().any { it.components.contains(scriptId.toString()) })

            syncOnlyData.applyTo(root)
            assertNotNull(child.component(scriptId) as? NodeScriptComponent)
        }

        // Restoring from full save resumes persisted state on a new scene.
        newScene().use { reloadedScene ->
            val reloadedRoot = reloadedScene.create("root")
            PrefabOverrides.replace(reloadedRoot, fullSaved)
            assertTrue(executor.events.any { it == "start:pack:turret.node.kts:11:default" })
        }
    }

    @Test
    fun `dynamic script keeps its path while waiting for the namespace without any saved fields`() {
        val path = "pack:quest.node.kts"
        executor.unavailableNamespaces += "pack"
        val saved = newScene().use { scene ->
            val owner = scene.create("npc")
            assertTrue(NodeScriptRuntime.attach(owner, path))
            assertNotNull(SceneWorldData.write(owner))
        }
        newScene().use { scene ->
            val owner = scene.create("npc")
            SceneWorldData.apply(owner, saved)
            assertEquals(setOf(path), NodeScriptRuntime.paths(owner))
            assertEquals(saved, SceneWorldData.write(owner))
            assertTrue(executor.handles.isEmpty())
            executor.unavailableNamespaces.clear()
            NodeScriptRuntime.resumeNamespace("pack")
            assertEquals(1, executor.handles.size)
        }
    }

    @Test
    fun `a placement restores script state before starting its subscriptions`() {
        lateinit var wallet: Wallet
        executor.createNode = { owner, id, path ->
            val scope = CoroutineScope(dispatcher + SupervisorJob(executor.scope.coroutineContext.job))
            Wallet(path, NodeBinding(owner, id, scope)).also { wallet = it }
        }
        TestScenePrefab(NodeScriptComponent("pack:wallet.node.kts")).use { fixture ->
            val save = newScene().use { scene ->
                val owner = scene.create("seller")
                owner.setSceneSource(fixture.source)
                wallet.money = 13
                assertEquals(listOf("balance"), wallet.changes)
                wallet.reputation = 7
                wallet.visible = false
                assertNotNull(SceneWorldData.write(owner))
            }
            val previous = wallet
            newScene().use { scene ->
                SceneWorldData.apply(scene.create("seller"), save)
                assertNotSame(previous, wallet)
                assertEquals(13, wallet.money)
                assertEquals(7, wallet.reputation)
                assertTrue(wallet.visible)
            }
        }
    }

    @Test
    fun `node inspection save and public field updates share one instance`() {
        lateinit var wallet: Wallet
        executor.createNode = { owner, id, path ->
            val scope = CoroutineScope(dispatcher + SupervisorJob(executor.scope.coroutineContext.job))
            Wallet(path, NodeBinding(owner, id, scope)).also { wallet = it }
        }
        newScene().use { server ->
            val owner = server.create("seller")
            val queue = SceneFieldSync()
            server.onChanged.register { queue.record(it) }
            val id = owner.attach(NodeScriptComponent("pack:wallet.node.kts"))
            val info = wallet.editor.describe(wallet.path)
            assertEquals(
                setOf("balance", "reputation", "visible", "greeting"),
                Json.parseToJsonElement(info.values).jsonObject.keys
            )
            assertFalse(wallet.editor.apply(JsonObject(mapOf("balance" to JsonPrimitive(15)))))
            assertEquals(15, wallet.money)
            wallet.reputation = 7
            wallet.visible = false
            wallet.greeting = "Hello"
            val saved = ScenePrefab.branch(owner, ComponentProjection.TRANSFER)
            Scene(SceneContext.CLIENT_DATA).use { client ->
                val mirror = client.create("seller")
                val baseline = assertNotNull(queue.drain(owner))
                assertEquals(setOf("balance", "visible"), baseline.fields.single().fields.allKeys)
                baseline.applyTo(mirror)
                assertNull(mirror.component(id))
                assertEquals(15, assertNotNull(mirror.syncedScriptFields(id)).getInt("balance"))
                wallet.reputation++
                assertFalse(queue.pending)
                wallet.money++
                val delta = assertNotNull(queue.drain(owner))
                assertNull(delta.nodes)
                assertEquals(setOf("balance"), delta.fields.single().fields.allKeys)
                delta.applyTo(mirror)
                assertEquals(16, assertNotNull(mirror.syncedScriptFields(id)).getInt("balance"))
                owner.detach(id)
                assertNotNull(queue.drain(owner)).applyTo(mirror)
                assertNull(mirror.syncedScriptFields(id))
            }
            PrefabOverrides.replace(owner, saved)
            assertEquals(15, wallet.money)
            assertEquals(7, wallet.reputation)
            assertTrue(wallet.visible)
            assertEquals("Welcome", wallet.greeting)
            val preview = ScenePrefab.branch(owner)
            val operation = preview.ops.filterIsInstance<PrefabOp.SetComponent>().single()
            val script = assertIs<NodeScriptComponent>(SceneComponentData.readPrefab(operation.component).data)
            assertEquals("pack:wallet.node.kts", script.path)
            assertFalse(operation.component.contains("state"))
            val previous = wallet
            val fingerprint = Fingerprint("v2", "wallet", "test")
            val runtime = owner.component(id) as ServerNodeScriptRuntime
            runtime.reloadChanged(NodeReloadPlan({ fingerprint }, { Result.success(FakeProgram(fingerprint)) }))
            dispatcher.runTasks()
            assertNotSame(previous, wallet)
            assertEquals(16, wallet.money)
            assertFailsWith<IllegalStateException> { previous.money++ }
        }
    }

    @Test
    fun `two owners restore independent state for the same script in reverse order`() {
        val saves = newScene().use { scene ->
            val owners = listOf("left", "right").map { name ->
                scene.create(name).apply { attach(NodeScriptComponent("pack:turret.node.kts")) }
            }
            executor.handles[0].increment(3)
            executor.handles[1].increment(8)
            owners.map { ScenePrefab.branch(it, ComponentProjection.TRANSFER) }
        }
        executor.events.clear()
        newScene().use { scene ->
            saves.reversed().forEachIndexed { index, tag ->
                PrefabOverrides.replace(scene.create("root$index"), tag)
            }
            assertEquals(
                listOf("start:pack:turret.node.kts:8:default", "start:pack:turret.node.kts:3:default"),
                executor.events.filter { it.startsWith("start:") },
            )
        }
    }

    @Test
    fun `reload during pause replaces the script only when enabled again`() {
        newScene().use { scene ->
            val root = scene.create("root")
            val id = root.attach(NodeScriptComponent("pack:reload.node.kts"))
            val runtime = root.component(id) as ServerNodeScriptRuntime
            executor.handles.single().increment(5)
            root.setComponentEnabled(id, false)
            dispatcher.runTasks()
            val updated = Fingerprint("v2", "layout2", "rt")
            runtime.reloadChanged(
                NodeReloadPlan(
                    fingerprint = { updated },
                    compile = { Result.success(FakeProgram(updated)) },
                )
            )
            dispatcher.runTasks()
            assertEquals(1, executor.handles.size)
            root.setComponentEnabled(id, true)
            dispatcher.runTasks()
            assertEquals(2, executor.handles.size)
            assertTrue("start:pack:reload.node.kts:5:default" in executor.events)
        }
    }

    @Test
    fun `hot reload waits for previous stop completion before starting replacement`() {
        val hold = CountDownLatch(1)
        executor.holdNextCleanup = hold
        val updated = Fingerprint("v2", "layout2", "rt")
        val plan = NodeReloadPlan(
            fingerprint = { updated },
            compile = { Result.success(FakeProgram(updated)) },
        )

        newScene().use { scene ->
            val root = scene.create("root")
            val id = root.attach(NodeScriptComponent("pack:reload.node.kts"))
            val runtime = root.component(id) as ServerNodeScriptRuntime
            val first = executor.handles.single()
            first.increment(5)

            runtime.reloadChanged(plan)
            dispatcher.runTasks()
            // Replacement must still be waiting while cleanup is blocked.
            assertEquals(1, executor.handles.size)

            hold.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (executor.handles.size < 2 && System.nanoTime() < deadline) {
                dispatcher.runTasks()
                Thread.sleep(5)
            }
            assertEquals(2, executor.handles.size)
            val stopIdx = executor.events.indexOf("stop:pack:reload.node.kts")
            val secondStartIdx = executor.events.indexOf("start:pack:reload.node.kts:5:default")
            assertTrue(stopIdx >= 0 && secondStartIdx > stopIdx)
        }
    }

    @Test
    fun `namespace suspend keeps state dormant and deferred host activation starts on level join`() {
        executor.hostReady = false
        newScene().use { scene ->
            val root = scene.create("root")
            assertTrue(NodeScriptRuntime.attach(root, "pack:deferred.node.kts"))
            assertEquals(0, executor.handles.size)

            executor.hostReady = true
            NodeScriptRuntime.activatePending(scene)
            assertEquals(1, executor.handles.size)
            executor.handles.single().increment(4)

            NodeScriptRuntime.suspendNamespace("pack")
            dispatcher.runTasks()
            assertEquals(1, executor.events.count { it == "stop:pack:deferred.node.kts" })

            NodeScriptRuntime.resumeNamespace("pack")
            assertEquals(2, executor.handles.size)
            assertTrue("start:pack:deferred.node.kts:4:default" in executor.events)
        }
    }

    @Test
    fun `editor apply values restarts running script when requested and keeps node alive`() {
        newScene().use { scene ->
            val root = scene.create("root")
            assertTrue(NodeScriptRuntime.attach(root, "pack:editable.node.kts"))
            val info = NodeScriptRuntime.editors(root).single()
            assertEquals("pack:editable.node.kts", info.path)

            assertTrue(
                NodeScriptRuntime.applyEditorValues(
                    root,
                    "pack:editable.node.kts",
                    JsonObject(mapOf("setting" to JsonPrimitive("alert"))),
                )
            )
            dispatcher.runTasks()
            assertEquals(2, executor.handles.size)
            assertTrue("start:pack:editable.node.kts:0:alert" in executor.events)
            assertFalse(SceneComponentData.synced(NodeScriptComponent()))
        }
    }

    @Test
    fun `scene owner scripts start persist restart and report execution transitions`() {
        val hold = CountDownLatch(1)
        val savedSceneComponents: CompoundTag
        newScene().use { scene ->
            var notifications = 0
            NodeScriptRuntime.onExecutionChanged(scene) { notifications++ }

            executor.holdNextCleanup = hold
            assertTrue(NodeScriptRuntime.start(scene, "pack:server.node.kts", nodeSave(null), entry = "boot"))
            assertTrue(NodeScriptRuntime.contains(scene, "pack:server.node.kts"))
            assertEquals(setOf("pack:server.node.kts"), NodeScriptRuntime.paths(scene))
            assertEquals(setOf("pack:server.node.kts"), NodeScriptRuntime.executionPaths(scene))
            assertTrue("entry:boot" in executor.events)
            assertTrue(notifications > 0)

            executor.handles.single().increment(9)
            savedSceneComponents = SceneComponentData.write(scene, syncOnly = false)

            assertTrue(NodeScriptRuntime.start(scene, "pack:server.node.kts", nodeSave(null)))
            dispatcher.runTasks()
            assertTrue(NodeScriptRuntime.isStopping(scene, "pack:server.node.kts"))
            assertTrue(NodeScriptRuntime.isStarting(scene, "pack:server.node.kts"))
            assertTrue(NodeScriptRuntime.contains(scene, "pack:server.node.kts"))
            assertEquals(1, executor.handles.size)

            hold.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (executor.handles.size < 2 && System.nanoTime() < deadline) {
                dispatcher.runTasks()
                Thread.sleep(5)
            }
            assertEquals(2, executor.handles.size)
            assertFalse(NodeScriptRuntime.isStopping(scene, "pack:server.node.kts"))
            assertFalse(NodeScriptRuntime.isStarting(scene, "pack:server.node.kts"))
        }

        newScene().use { reloaded ->
            SceneComponentData.apply(reloaded, savedSceneComponents, syncOnly = false)
            assertTrue("start:pack:server.node.kts:9:default" in executor.events)
        }
    }

    @Test
    fun `hot reload expects one receiver for scene script and two for scene object script`() {
        val updated = Fingerprint("v3", "layout3", "rt")
        val mismatchedPlan = NodeReloadPlan(
            fingerprint = { updated },
            compile = { Result.success(FakeProgram(updated, implicitReceiverCount = 1)) },
        )

        newScene().use { scene ->
            val sceneId = scene.attach(NodeScriptComponent("pack:scene_script.node.kts"))
            val root = scene.create("root")
            val objId = root.attach(NodeScriptComponent("pack:obj_script.node.kts"))

            val sceneRuntime = scene.component(sceneId) as ServerNodeScriptRuntime
            val objRuntime = root.component(objId) as ServerNodeScriptRuntime

            sceneRuntime.reloadChanged(mismatchedPlan)
            objRuntime.reloadChanged(mismatchedPlan)
            dispatcher.runTasks()

            assertEquals(2, executor.events.count { it == "start:pack:scene_script.node.kts:0:default" })
            assertEquals(1, executor.events.count { it == "start:pack:obj_script.node.kts:0:default" })
        }
    }
}
