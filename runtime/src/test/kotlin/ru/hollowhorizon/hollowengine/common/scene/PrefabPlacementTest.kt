package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import org.junit.jupiter.api.io.TempDir
import java.io.File
import ru.hollowhorizon.hollowengine.api.Persistent
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.PrefabTemplate
import ru.hollowhorizon.hollowengine.client.ui.ide.files.bytes
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.attachments.components.NoAi
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneFieldSync
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmitterSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxPlaneSpec
import java.util.UUID
import kotlin.test.*

class PrefabPlacementTest {
    @Registerable
    @SerialName("place:value")
    @RequiresExtension(ComponentOwner::class)
    class Value : Component() {
        @Persistent @Syncable var amount = 0f
        @Syncable var target: SceneObject? by nodeRef()
    }

    private val types = TestComponentTypes()
    private val source = TestPrefabSource("place")
    private val path = "place:asset".rl
    private val other = "place:other".rl
    private val id = UUID.randomUUID()
    private val attachment = UUID.randomUUID()

    @BeforeTest
    fun setup() {
        for (type in listOf(Value::class, UiSurface::class, UiButton::class, UiPadding::class, UiText::class,
                NoAi::class, ChildOf::class, VfxEmitterSpec::class, VfxPlaneSpec::class, Mesh::class)) types.register(type)
        ScenePrefabs.register(source)
    }

    @AfterTest
    fun cleanup() {
        ScenePrefabs.unregister(source.namespace)
        types.close()
    }

    private fun op(value: Component, key: UUID = id, path: List<String> = emptyList()) =
        PrefabOp.SetComponent(path, key, assertNotNull(SceneComponentData.encode(value, true)))

    private fun button(translate: Boolean = false) = ScenePrefab.of(ops = listOf(
        op(UiPadding(), attachment), op(UiButton("template", translate)),
    ))

    @Test
    fun widgetInsertionCombinesTheWholeResultAndRetainsIndependentEdits() {
        source.files[path] = button()
        Scene(SceneContext.SERVER).use { scene ->
            val canvas = scene.create("canvas")
            assertNotNull(button().childProblem(canvas))
            canvas.attach(UiSurface())
            assertNull(button().childProblem(canvas))
            val nodes = listOf("one", "two").map { name ->
                val slot = canvas.create(name)
                slot.setSceneSource(SceneSource(path.toString()))
                val spec = assertIs<UiButton>(slot.component(id))
                spec.label = name
                assertTrue(slot.componentOfType<UiPadding>()!!.isActive)
                assertNotNull(ScenePrefab.of(ops = listOf(op(UiText(), UUID.randomUUID()))).placementProblem(slot))
                slot
            }
            source.files[path] = button(translate = true)
            scene.reloadSources()
            for (slot in nodes) {
                val spec = assertIs<UiButton>(slot.component(id))
                assertEquals(slot.name, spec.label)
                assertTrue(spec.translate)
            }
            source.files[path] = button().withConditions(listOf(PrefabCondition(listOf("place:value"))))
            scene.reloadSources()
            for (slot in nodes) {
                assertNotNull(slot.sourceProblem)
                assertEquals(slot.name, assertIs<UiButton>(slot.component(id)).label)
                assertEquals(path.toString(), slot.sceneSource?.location)
            }
        }
    }

    @Test
    fun explicitConditionsUseDestinationBeforeContributionAndSurviveSerialization() {
        val own = PrefabCondition(listOf("place:value"))
        val document = ScenePrefab.of(ops = listOf(op(Value())))
        val required = document.withConditions(listOf(own))
        assertEquals(required, ScenePrefab.read(required.bytes()))
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("host")
            assertNotNull(required.placementProblem(root))
            scene.attach(Value())
            val rules = listOf(
                own.copy(search = ComponentSearch.SCENE),
                own.copy(search = ComponentSearch.SELF, excluded = true),
            )
            assertNull(document.withConditions(rules).placementProblem(root))
            root.attach(Value(), id)
            assertNotNull(document.withConditions(rules).placementProblem(root))
            val any = PrefabCondition(listOf("place:value", "hollowengine:ui/button"), ComponentSearch.ANCESTORS, ComponentMatch.ANY)
            val child = root.create("child")
            assertNull(ScenePrefab.of(conditions = listOf(any)).childProblem(child))
            assertNotNull(ScenePrefab.of(conditions = listOf(any.copy(search = ComponentSearch.PARENT))).childProblem(child))
            assertNotNull(ScenePrefab.of(conditions = listOf(any.copy(match = ComponentMatch.ALL))).childProblem(child))
            assertNull(ScenePrefab.of(conditions = listOf(any.copy(search = ComponentSearch.SELF_AND_ANCESTORS))).placementProblem(child))
        }
    }

    @Test
    fun replacingSourceExcludesOldDefaultsAndRejectsNestedEntityData() {
        source.files[path] = ScenePrefab.of(ops = listOf(op(Value())))
        source.files[other] = ScenePrefab.of(conditions = listOf(PrefabCondition(listOf("place:value"))))
        Scene(SceneContext.SERVER).use { scene ->
            val node = scene.create("model")
            node.setSceneSource(SceneSource(path.toString()))
            val original = assertIs<Value>(node.component(id))
            assertFailsWith<IllegalArgumentException> { node.setSceneSource(SceneSource(other.toString())) }
            assertSame(original, node.component(id))
            source.files[other] = ScenePrefab.of(ops = listOf(op(NoAi())))
            scene.reloadSources()
            val nested = node.create("held")
            assertFailsWith<IllegalArgumentException> { nested.setSceneSource(SceneSource(other.toString())) }
            assertNull(scene.component(id))
            assertNull(nested.sceneSource)
        }
    }

    @Test
    fun particleRequiresAnEmitterUntilTheAuthorRemovesTheCondition() {
        val doc = PrefabTemplate.PARTICLE.create()
        Scene(SceneContext.SERVER).use { scene ->
            val host = scene.create("host")
            assertNotNull(doc.childProblem(host))
            assertNull(doc.withConditions(emptyList()).childProblem(host))
            host.attach(VfxEmitterSpec())
            assertNull(doc.childProblem(host))
            assertTrue(doc.ops.none { it is PrefabOp.AddNode })
            val node = host.create("particle")
            doc.applyTo(node)
            assertNotNull(node.componentOfType<VfxPlaneSpec>())
            assertTrue(node.isTemplate)
        }
    }

    @Test
    fun switchingOwnerPreservesIdsHistoryAndRejectsIncompatibleBaseOrAnimation() {
        val prefab = ScenePrefab.of(ops = listOf(op(Value()), PrefabOp.AddNode(name = "Model")))
        HollowIdePrefabDocument(prefab.bytes()).use { doc ->
            val bytes = doc.encode()
            val track = PropertyAnimationTrack(null, id, "amount", emptyList())
            assertFalse(doc.setOwnerType(PrefabOwner.SCENE) { mapOf("linked" to AnimationAsset(properties = listOf(track))) })
            assertTrue(doc.placementIssue.orEmpty().contains("linked"))
            assertFalse(doc.isModified)
            assertContentEquals(bytes, doc.encode())
            assertTrue(doc.setOwnerType(PrefabOwner.SCENE))
            assertNull(doc.root.component(id))
            assertEquals(Value::class, assertIs<ComponentConfig>(doc.root.scene.component(id)).type.type)
            assertTrue(doc.history.undo())
            assertEquals(Value::class, assertIs<ComponentConfig>(doc.root.component(id)).type.type)
            assertTrue(doc.history.redo())
            source.files[path] = prefab
            assertFalse(doc.setBase(path.toString()))
            assertNull(doc.prefab.base)
            val saved = ScenePrefab.read(doc.encode())
            Scene(SceneContext.SERVER).use { scene ->
                saved.applyTo(scene)
                assertEquals(listOf("Model"), scene.children.map { it.name })
                assertIs<Value>(scene.component(id))
            }
        }
    }

    @Test
    fun sceneWithNoModelAndMultipleRootsRoundTripsThroughStateTransferAndNetwork() {
        Scene(SceneContext.SERVER).use { scene ->
            val queue = SceneFieldSync()
            scene.onChanged.register { queue.record(it) }
            val value = scene.addComponent<Value>(id)
            value.amount = 3f
            Scene(SceneContext.SERVER).use { restored ->
                SceneWorldData.apply(restored, assertNotNull(SceneWorldData.write(scene)))
                assertTrue(restored.children.isEmpty())
                assertEquals(3f, restored.componentOfType<Value>()?.amount)
            }
            Scene(SceneContext.CLIENT_DATA).use { client ->
                queue.baseline(scene).applyTo(client)
                assertTrue(client.children.isEmpty())
                assertEquals(3f, client.componentOfType<Value>()?.amount)
                val left = scene.create("left")
                left.addComponent<Value>(id).amount = 4f
                val right = scene.create("right")
                right.addComponent<Value>(id).amount = 5f
                value.target = right
                assertNotNull(queue.drain(scene)).applyTo(client)
                assertEquals(listOf("left", "right"), client.children.map { it.name })
                assertSame(client.children.last(), client.componentOfType<Value>()?.target)
                right.componentOfType<Value>()!!.amount = 6f
                val delta = assertNotNull(queue.drain(scene))
                assertNull(delta.nodes)
                delta.applyTo(client)
                assertEquals(6f, client.children.last().componentOfType<Value>()?.amount)
                assertEquals(4f, client.children.first().componentOfType<Value>()?.amount)
                val snapshot = PrefabPlacement.capture(scene, ComponentProjection.TRANSFER)
                Scene(SceneContext.SERVER).use { copy ->
                    PrefabPlacement.replace(copy, snapshot)
                    assertSame(copy.children.last(), copy.componentOfType<Value>()?.target)
                    assertEquals(6f, copy.children.last().componentOfType<Value>()?.amount)
                }
                right.remove()
                assertNotNull(queue.drain(scene)).applyTo(client)
                assertNull(client.componentOfType<Value>()?.target)
            }
        }
    }

    @Test
    fun transferAndSaveProjectRestFieldsAndOmitTransientBindings() {
        Scene(SceneContext.SERVER).use { scene ->
            val model = scene.create("model")
            val hand = model.create("hand")
            val live = scene.addComponent<Value>(id)
            live.amount = 2f
            val link = model.addComponent<Value>(id)
            link.target = hand
            val before = SceneWorldData.write(scene, model)
            val player = AnimationScenePlayer()
            val clip = AnimationAsset(
                properties = listOf(PropertyAnimationTrack(SceneAddress.scene(), id, "amount",
                    listOf(TrackCurve(0, keys = listOf(CurveKey(0f, 9f)))))),
                attachments = listOf(AnimationAttachment(SceneAddress.scene(), attachment,
                    assertNotNull(SceneComponentData.encode(ChildOf(SceneAddress.self("hand")), true)))),
            )
            player.apply(model, null, listOf(AnimationMoment(clip, 0f, 1f)))
            assertEquals(9f, live.amount)
            assertNotNull(scene.component(attachment))
            assertEquals(before, SceneWorldData.write(scene, model))
            val transfer = PrefabPlacement.capture(scene, ComponentProjection.TRANSFER)
            Scene(SceneContext.SERVER).use { copy ->
                PrefabPlacement.replace(copy, transfer)
                assertEquals(2f, copy.componentOfType<Value>()?.amount)
                assertNull(copy.component(attachment))
                val root = copy.children.single()
                assertSame(root.child("hand"), root.componentOfType<Value>()?.target)
            }
            player.clear()
        }
    }

    @Test
    fun ownerEditsDoNotNeedAModelOrPermitCrossSceneWrites(@TempDir project: File) {
        val old = ScenePrefabs.sandbox
        ScenePrefabs.reloadSandbox(SandboxPrefabSource(project, "place_world"))
        try {
            val saved = Scene(SceneContext.SERVER).use { scene ->
                val edit = SceneEdit.Component(SceneAddress.scene(), id, null, op(Value().apply { amount = 8f }).component)
                assertFalse(SceneWorldVariant.edit(scene, edit.copy(target = SceneAddress.scene(UUID.randomUUID())), true))
                val private = assertNotNull(SceneComponentData.encode(NoAi(), true))
                assertFalse(SceneWorldVariant.edit(scene, edit.copy(after = private), true))
                assertTrue(SceneWorldVariant.edit(scene, edit, false))
                assertTrue(scene.children.isEmpty())
                assertNotNull(SceneWorldData.write(scene))
            }
            Scene(SceneContext.SERVER).use { scene ->
                SceneWorldData.apply(scene, saved)
                assertTrue(scene.children.isEmpty())
                assertEquals(8f, scene.componentOfType<Value>()?.amount)
                val edit = SceneEdit.Component(SceneAddress.scene(), id, scene.editComponentData(id, false), null)
                assertTrue(SceneWorldVariant.edit(scene, edit, false))
                assertNull(SceneWorldData.write(scene))
            }
        } finally {
            ScenePrefabs.reloadSandbox(old)
        }
    }

    @Test
    fun unknownSceneStateCanBeRestoredAfterRegistration() {
        val saved = Scene(SceneContext.SERVER).use { scene ->
            scene.addComponent<Value>(id).amount = 17f
            assertNotNull(SceneWorldData.write(scene))
        }
        types.close()
        Scene(SceneContext.SERVER).use { scene ->
            SceneWorldData.apply(scene, saved)
            assertNull(scene.component(id))
            assertEquals(saved, SceneWorldData.write(scene))
            types.register(Value::class)
            SceneBindingCleanup.cleanup(scene)
            assertEquals(17f, scene.componentOfType<Value>()?.amount)
        }
    }

    @Test
    fun linkedSceneProjectsItsOwnDescendantsAndTransformsToAnUnlinkedClient() {
        val pose = SceneTransformSerializer.writePose(TrsTransformF().translate(3f, 4f, 5f))
        source.files[path] = ScenePrefab.of(ownerType = PrefabOwner.SCENE, ops = listOf(
            PrefabOp.AddNode(name = "Model", pose = pose),
            PrefabOp.AddNode(listOf("Model"), "hand", pose),
            op(Value().apply { amount = 2f }, path = listOf("Model", "hand")),
        ))
        Scene(SceneContext.SERVER).use { server ->
            server.setSceneSource(SceneSource(path.toString()))
            fun verify(scene: Scene) {
                val model = scene.children.single()
                assertEquals(3f, model.localTransform.translation.x)
                val hand = assertNotNull(model.child("hand"))
                assertEquals(4f, hand.localTransform.translation.y)
                assertEquals(2f, hand.componentOfType<Value>()?.amount)
            }
            Scene(SceneContext.CLIENT_DATA).use { client ->
                SceneFieldSync().baseline(server).applyTo(client)
                verify(client)
            }
            Scene(SceneContext.CLIENT_DATA).use { mirror ->
                PrefabPlacement.replace(mirror, ScenePrefab.capture(server))
                verify(mirror)
            }
            Scene(SceneContext.SERVER).use { moved ->
                moved.setSceneSource(server.sceneSource)
                PrefabPlacement.replace(moved, PrefabPlacement.capture(server, ComponentProjection.TRANSFER))
                verify(moved)
            }
        }
    }

    @Test
    fun sceneAndBranchStateWithTheSameIdRoundTripIndependently() {
        val saved = Scene(SceneContext.SERVER).use { scene ->
            val actor = scene.create("actor")
            val prop = scene.create("prop")
            scene.attach(Value().apply { amount = 9f }, id)
            actor.attach(Value().apply { amount = 4f }, id)
            prop.attach(Value().apply { amount = 2f }, id)
            assertNotNull(SceneWorldData.write(scene, actor))
        }
        Scene(SceneContext.SERVER).use { scene ->
            SceneWorldData.apply(scene, saved)
            assertEquals(9f, assertIs<Value>(scene.component(id)).amount)
            val values = scene.children.associate { it.name to assertIs<Value>(it.component(id)).amount }
            assertEquals(mapOf("actor" to 4f, "prop" to 2f), values)
        }
        SceneWorldData.duplicate(saved)
        Scene(SceneContext.SERVER).use { copy ->
            SceneWorldData.apply(copy, saved)
            assertNull(copy.component(id))
            assertEquals(setOf("actor", "prop"), copy.children.map { it.name }.toSet())
            assertTrue(copy.children.all { it.component(id) == null })
        }
    }

    @Test
    fun linkedSceneChecksTheReferringDocumentBeforeTheSourceProvidesComponents() {
        source.files[path] = ScenePrefab.of(ownerType = PrefabOwner.SCENE, ops = listOf(op(Value())))
        val link = ScenePrefab.of(path.toString(), ownerType = PrefabOwner.SCENE,
            conditions = listOf(PrefabCondition(listOf("place:value"))))
        Scene(SceneContext.SERVER).use { scene ->
            val problem = assertNotNull(link.placementProblem(scene))
            assertEquals(problem, assertFailsWith<IllegalArgumentException> { SceneWorldVariant.spawn(scene, link) }.message)
            assertNull(scene.sceneSource)
            assertNull(scene.component(id))
        }
    }

    @Test
    fun sceneRootCollisionHasTheSameDiagnosticBeforeAndDuringPlacement() {
        val prefab = ScenePrefab.of(ownerType = PrefabOwner.SCENE, ops = listOf(
            PrefabOp.AddNode(name = "Hand"), PrefabOp.AddNode(name = "Model"), op(NoAi()),
        ))
        Scene(SceneContext.SERVER).use { scene ->
            val model = scene.create("Model")
            val problem = assertNotNull(prefab.placementProblem(scene))
            assertEquals(problem, assertFailsWith<IllegalArgumentException> { prefab.applyTo(scene) }.message)
            assertSame(model, scene.children.single())
            assertNull(scene.component(id))
        }
    }

    @Test
    fun derivedNodePrefabCannotPromoteSceneOnlyComponents() {
        source.files[path] = ScenePrefab.of(ops = listOf(op(NoAi())))
        val derived = ScenePrefab.of(base = path.toString(), ops = listOf(PrefabOp.AddNode(name = "Hand")))
        source.files[other] = derived
        Scene(SceneContext.SERVER).use { scene ->
            val actor = scene.create("actor")
            assertNotNull(derived.placementProblem(actor))
            assertFailsWith<IllegalArgumentException> { actor.setSceneSource(SceneSource(other.toString())) }
            assertNull(actor.sceneSource)
            assertNull(actor.child("Hand"))
            assertNull(scene.component(id))
            val sibling = scene.create("fixture")
            val nested = sibling.create("prop")
            assertNotNull(derived.placementProblem(nested))
            assertFailsWith<IllegalArgumentException> { derived.applyTo(nested) }
            assertNull(nested.sceneSource)
            assertTrue(scene.activeBindings(NoAi::class).isEmpty())
        }
    }

    @Test
    fun sceneSpawningKeepsBothBranchesAndCanRecoverAnUnavailableSource(@TempDir project: File) {
        val old = ScenePrefabs.sandbox
        ScenePrefabs.reloadSandbox(SandboxPrefabSource(project, "world_placement"))
        try {
            val prefab = ScenePrefab.of(ownerType = PrefabOwner.SCENE, ops = listOf(
                PrefabOp.AddNode(name = "Left"), PrefabOp.AddNode(name = "Right"),
                op(Value().apply { amount = 5f }), op(Value().apply { amount = 7f }, path = listOf("Left")),
            ))
            val saved = Scene(SceneContext.SERVER).use { scene ->
                SceneWorldVariant.spawn(scene, prefab)
                assertNotNull(SceneWorldData.write(scene))
            }
            Scene(SceneContext.SERVER).use { scene ->
                SceneWorldData.apply(scene, saved)
                assertEquals(setOf("Left", "Right"), scene.children.map { it.name }.toSet())
                assertEquals(5f, scene.componentOfType<Value>()?.amount)
                assertEquals(7f, scene.resolve(SceneAddress(listOf("Left")))?.componentOfType<Value>()?.amount)
            }
            source.files[path] = prefab
            val linked = Scene(SceneContext.SERVER).use { scene ->
                SceneWorldVariant.spawn(scene, ScenePrefab.of(path.toString(), ownerType = PrefabOwner.SCENE))
                scene.resolve(SceneAddress(listOf("Left")))!!.componentOfType<Value>()!!.amount = 13f
                assertNotNull(SceneWorldData.write(scene))
            }
            source.files.remove(path)
            ScenePrefabs.invalidate(SceneContext.SERVER.side, path)
            Scene(SceneContext.SERVER).use { scene ->
                SceneWorldData.apply(scene, linked)
                assertNotNull(scene.sourceProblem)
                assertEquals(path.toString(), scene.sceneSource?.location)
                assertTrue(scene.children.isEmpty())
                assertEquals(linked, SceneWorldData.write(scene))
                source.files[path] = prefab
                scene.reloadSources()
                assertNull(scene.sourceProblem)
                assertEquals(2, scene.children.size)
                assertEquals(13f, scene.resolve(SceneAddress(listOf("Left")))?.componentOfType<Value>()?.amount)
            }
        } finally {
            ScenePrefabs.reloadSandbox(old)
        }
    }

    @Test
    fun sceneSourceOwnsNamedRootsAndKeepsLastValidInstance() {
        val prefab = ScenePrefab.of(ownerType = PrefabOwner.SCENE, ops = listOf(
            op(Value().apply { setRefAddress("target", SceneAddress.self("Tool")) }),
            PrefabOp.AddNode(name = "Model"), PrefabOp.AddNode(name = "Tool"),
            op(Value(), path = listOf("Model")),
        ))
        source.files[path] = prefab
        Scene(SceneContext.SERVER).use { scene ->
            val ref = SceneSource(path.toString())
            scene.setSceneSource(ref)
            val service = assertIs<Value>(scene.component(id))
            assertSame(scene.children.last(), service.target)
            source.files[path] = ScenePrefab.empty()
            scene.reloadSources()
            assertNotNull(scene.sourceProblem)
            assertSame(service, scene.component(id))
            source.files[path] = prefab
            scene.reloadSources()
            assertNull(scene.sourceProblem)
            scene.setSceneSource(null)
            assertTrue(scene.children.isEmpty())
            assertNull(scene.component(id))
        }
    }
}
