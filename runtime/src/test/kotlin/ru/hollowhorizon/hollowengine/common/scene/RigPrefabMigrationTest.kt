package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.coroutines.flow.MutableStateFlow
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.testModelFlowResolver
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.colliders.Collider
import ru.hollowhorizon.hollowengine.common.colliders.placeSceneColliders
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.migration.RigPrefabMigration
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.test.*
import ru.hollowhorizon.hollowengine.client.models.internal.Mesh as AssetMesh
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene
import ru.hollowhorizon.hollowengine.common.attachments.components.Model as LegacyModel

class RigPrefabMigrationTest {
    private val namespace = "test_rig_prefab"
    private val storedPrefabs = LinkedHashMap<ResourceLocation, ScenePrefab>()
    private val prefabSource = object : PrefabSource {
        override val namespace: String = this@RigPrefabMigrationTest.namespace
        override fun list(): List<ResourceLocation> = storedPrefabs.keys.toList()
        override fun read(id: ResourceLocation): ScenePrefab? = storedPrefabs[id]
    }
    private val descriptors = listOf(
        ComponentDescriptor("test:rig_mesh".rl, Mesh::class, Mesh.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        ComponentDescriptor("test:rig_sound".rl, Sound::class, Sound.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        ComponentDescriptor("test:rig_collider".rl, Collider::class, Collider.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        ComponentDescriptor("test:rig_item_slot".rl, ItemSlot::class, ItemSlot.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        ComponentDescriptor("test:rig_vfx".rl, VfxComponent::class, VfxComponent.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
    )
    private val registeredDescriptors = ArrayList<ResourceLocation>()

    @BeforeTest
    fun setUp() {
        ModelPrefabImporter.ensureArmatureDescriptor()
        for (descriptor in descriptors) {
            if (ComponentDescriptorRegistry.descriptorOrNull(descriptor.id) == null &&
                ComponentDescriptorRegistry.descriptorOrNull(descriptor.value) == null
            ) {
                ComponentDescriptorRegistry.register(descriptor)
                registeredDescriptors += descriptor.id
            }
        }
        ScenePrefabs.register(prefabSource)
    }

    @AfterTest
    fun tearDown() {
        ModelPrefabImporter.testModelResolver = null
        testModelFlowResolver = null
        ModelPrefabImporter.invalidate()
        ScenePrefabs.unregister(namespace)
        storedPrefabs.clear()
        registeredDescriptors.forEach(ComponentDescriptorRegistry::unregisterDescriptor)
        registeredDescriptors.clear()
    }

    private fun primitive(
        materialName: String,
        blend: PbrMaterial.Blend = PbrMaterial.Blend.OPAQUE,
        doubleSided: Boolean = false,
        emissive: Boolean = false,
    ) = Primitive(
        material = PbrMaterial(
            name = materialName,
            blend = blend,
            doubleSided = doubleSided,
            emissive = emissive,
        ),
    )

    private fun assetMesh(vararg primitives: Primitive) = AssetMesh(primitives.toList(), floatArrayOf())

    private fun buildModel(vararg roots: NodeDefinition): AssetModel =
        AssetModel(0, listOf(ModelScene(roots.toList())), emptySet())

    private fun sampleHeroModel(): AssetModel {
        val rightHand = NodeDefinition(
            2,
            "RightHandItem",
            mutableListOf(),
            TrsTransformF().translate(1f, 0f, 0f),
            mesh = assetMesh(primitive("cloth")),
        )
        val cape = NodeDefinition(
            3,
            "Cape",
            mutableListOf(),
            TrsTransformF(),
            mesh = assetMesh(primitive("cape_slot", blend = PbrMaterial.Blend.BLEND, doubleSided = true)),
        )
        val arm = NodeDefinition(
            1,
            "Arm_R",
            mutableListOf(rightHand),
            TrsTransformF().translate(0f, 2f, 0f),
            mesh = assetMesh(primitive("skin", emissive = true)),
        )
        rightHand.parent = arm
        val body = NodeDefinition(0, "Body", mutableListOf(arm, cape), TrsTransformF())
        arm.parent = body
        cape.parent = body
        return buildModel(body)
    }

    @Test
    fun `convert produces serializable derived ScenePrefab with poses, slots, materials, nested mounts, and diagnostics`() {
        val heroLoc = "$namespace:models/hero_convert.glb".rl
        val swordLoc = "$namespace:models/sword_convert.glb".rl
        val heroModel = sampleHeroModel()
        val swordBlade = NodeDefinition(0, "Blade", mutableListOf(), TrsTransformF().translate(0f, 0.5f, 0f))
        val swordModel = buildModel(swordBlade)

        val models = mapOf(heroLoc to heroModel, swordLoc to swordModel)
        val rig = ModelRig(
            attachments = listOf(
                VfxComponent(id = "aura", effect = "$namespace:vfx/aura.vfx"),
                LegacyModel(
                    id = "weapon",
                    model = swordLoc.toString(),
                    rig = ModelRig(
                        bones = mapOf(
                            "Blade" to RigBone(attachments = listOf(Sound(id = "hum"))),
                        ),
                    ),
                ),
            ),
            bones = mapOf(
                "Arm_R" to RigBone(
                    pose = RigPose(
                        position = Vec3f(0.5f, -0.5f, 0f),
                        scale = Vec3f(1f, 2f, 1f),
                    ),
                    material = "armor",
                    attachments = listOf(Collider(id = "arm_box")),
                ),
                // RightHandItem receives a Sound only -> default RightHandItem ItemSlot must be suppressed via RemoveComponent.
                "RightHandItem" to RigBone(
                    attachments = listOf(Sound(id = "grip")),
                ),
                "Cape" to RigBone(
                    hidden = true,
                ),
                "socket_extra" to RigBone(
                    origin = RigBoneOrigin(parent = "Arm_R", offset = Vec3f(0f, 0.25f, 0f)),
                    attachments = listOf(Collider(id = "socket_box")),
                ),
                "orphan_bone" to RigBone(
                    origin = RigBoneOrigin(parent = "NoSuchParent", offset = Vec3f(1f, 0f, 0f)),
                ),
            ),
            materials = mapOf(
                "armor" to MaterialSource.Texture(
                    texture = "minecraft:textures/block/iron_block.png".rl,
                    color = "#FFCC88",
                ),
                "cape_slot" to MaterialSource.Player(
                    player = "Notch",
                    part = PlayerSkinPart.CAPE,
                ),
            ),
        )

        val converted = RigPrefabMigration.convert(heroLoc, heroModel, rig, models::get)
        assertEquals(heroLoc.toString(), converted.base)

        val out = ByteArrayOutputStream()
        converted.write(out)
        val roundTripped = ScenePrefab.read(out.toByteArray().inputStream())
        assertEquals(converted.base, roundTripped.base)
        assertEquals(converted.ops.size, roundTripped.ops.size)

        ModelPrefabImporter.testModelResolver = { loc ->
            when (loc) {
                heroLoc.toString() -> heroModel
                swordLoc.toString() -> swordModel
                else -> null
            }
        }
        val eval = ScenePrefabs.evaluate(roundTripped, selfId = "$namespace:hero_rigged", side = LogicalSide.SERVER)
        assertFalse(eval.pending)
        assertEquals(1, eval.diagnostics.size)
        assertEquals(PrefabDiagnosticKind.MISSING_TARGET_NODE, eval.diagnostics.single().kind)

        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("actor")
            root.setMountSource(SceneSource("$namespace:hero_rigged"))
            PrefabEvaluator.mount(root, eval)

            assertEquals(VfxComponent(id = "aura", effect = "$namespace:vfx/aura.vfx"), root.component(rigComponentId("aura")))
            val weaponMount = assertNotNull(root.importedChild(ScenePathSegment("weapon")))
            assertEquals(SceneSource(swordLoc.toString()), weaponMount.sceneSource)
            val blade = assertNotNull(weaponMount.importedChild(ScenePathSegment("Blade")))
            assertEquals(Sound(id = "hum"), blade.component(rigComponentId("hum")))

            val body = assertNotNull(root.importedChild(ScenePathSegment("Body")))
            val armR = assertNotNull(body.importedChild(ScenePathSegment("Arm_R")))
            assertEquals(0.5f, armR.localTransform.translation.x, 1e-4f)
            assertEquals(1.5f, armR.localTransform.translation.y, 1e-4f)
            assertEquals(2f, armR.localTransform.scale.y, 1e-4f)
            assertNotNull(armR.component(rigComponentId("arm_box")) as? Collider)

            val armMesh = assertIs<Mesh>(armR.component(assetMeshComponentId(0)))
            assertEquals(
                MaterialRef.Inline(
                    texture = "minecraft:textures/block/iron_block.png",
                    color = Color.fromHex("#FFCC88"),
                    emissive = true,
                ),
                armMesh.material,
            )

            val rightHand = assertNotNull(armR.importedChild(ScenePathSegment("RightHandItem")))
            assertNull(rightHand.component(rigComponentId("item")))
            assertEquals(Sound(id = "grip"), rightHand.component(rigComponentId("grip")))

            val cape = assertNotNull(body.importedChild(ScenePathSegment("Cape")))
            assertFalse(cape.enabled)
            val capeMesh = assertIs<Mesh>(cape.component(assetMeshComponentId(0)))
            assertEquals(
                MaterialRef.Inline(
                    texture = TexturePresets.cape("Notch"),
                    blend = MaterialBlend.BLEND,
                    doubleSided = true,
                ),
                capeMesh.material,
            )

            val socketExtra = assertNotNull(armR.importedChild(ScenePathSegment("socket_extra")))
            assertEquals(0.25f, socketExtra.localTransform.translation.y, 1e-4f)
            assertNotNull(socketExtra.component(rigComponentId("socket_box")) as? Collider)
        }
    }

    @Test
    fun `converted rig prefab has client and server parity without double pose or collider duplication`() {
        val heroLoc = "$namespace:models/parity_hero.glb".rl
        val riggedPrefabId = "$namespace:parity_hero_rig".rl
        val heroModel = sampleHeroModel()
        val rig = ModelRig(
            attachments = listOf(Sound(id = "root_hum")),
            bones = mapOf(
                "Arm_R" to RigBone(
                    pose = RigPose(position = Vec3f(1.25f, 0f, 0f)),
                    attachments = listOf(Collider(id = "arm_collider")),
                ),
                "Cape" to RigBone(hidden = true),
                "GripSocket" to RigBone(
                    origin = RigBoneOrigin(parent = "RightHandItem", offset = Vec3f(0f, -0.5f, 0.25f)),
                    attachments = listOf(Sound(id = "swing")),
                ),
            ),
            materials = mapOf(
                "cloth" to MaterialSource.Texture(texture = "minecraft:textures/block/wool_white.png".rl),
            ),
        )

        storedPrefabs[riggedPrefabId] = RigPrefabMigration.convert(heroLoc, heroModel, rig)
        ModelPrefabImporter.testModelResolver = { if (it == heroLoc.toString()) heroModel else null }
        testModelFlowResolver = { if (it == heroLoc.toString()) MutableStateFlow(heroModel) else null }

        fun assertParity(context: SceneContext) {
            Scene(context).use { scene ->
                val root = scene.create("parity")
                root.setSceneSource(SceneSource(riggedPrefabId.toString()))

                assertTrue(root.hasModelArmature())
                assertEquals(Sound(id = "root_hum"), root.component(rigComponentId("root_hum")))

                val body = assertNotNull(root.importedChild(ScenePathSegment("Body")))
                val armR = assertNotNull(body.importedChild(ScenePathSegment("Arm_R")))
                assertEquals(1.25f, armR.localTransform.translation.x, 1e-4f)
                assertEquals(2f, armR.localTransform.translation.y, 1e-4f)

                // resetPose() on every pose node must keep the composed rig pose without doubling it.
                root.walkHierarchy().forEach(SceneObject::resetPose)
                assertEquals(1.25f, armR.localTransform.translation.x, 1e-4f)

                assertEquals(1, root.placeSceneColliders(MutableMat4f(), Vec3.ZERO).size)

                val cape = assertNotNull(body.importedChild(ScenePathSegment("Cape")))
                assertFalse(cape.enabled)

                val hand = assertNotNull(armR.importedChild(ScenePathSegment("RightHandItem")))
                val handMesh = assertIs<Mesh>(hand.component(assetMeshComponentId(0)))
                assertEquals(MaterialRef.Inline(texture = "minecraft:textures/block/wool_white.png"), handMesh.material)

                val gripSocket = assertNotNull(hand.importedChild(ScenePathSegment("GripSocket")))
                assertNull(gripSocket.createdId)
                assertEquals(-0.5f, gripSocket.localTransform.translation.y, 1e-4f)
                assertEquals(0.25f, gripSocket.localTransform.translation.z, 1e-4f)
                assertEquals(Sound(id = "swing"), gripSocket.component(rigComponentId("swing")))
            }
        }

        assertParity(SceneContext.SERVER)
        assertParity(ClientSceneContext())
    }

    @Test
    fun `duplicate-named bones receive rig overrides at every matching path while derived prefab overrides independently`() {
        val hydraLoc = "$namespace:models/hydra.glb".rl
        val rigBaseId = "$namespace:hydra_rig".rl
        val derivedId = "$namespace:hydra_custom".rl
        val leftFinger = NodeDefinition(3, "finger", mutableListOf(), TrsTransformF().translate(0f, 1f, 0f))
        val rightFinger = NodeDefinition(4, "finger", mutableListOf(), TrsTransformF().translate(0f, 2f, 0f))
        val hand1 = NodeDefinition(1, "hand", mutableListOf(leftFinger), TrsTransformF().translate(-1f, 0f, 0f))
        val hand2 = NodeDefinition(2, "hand", mutableListOf(rightFinger), TrsTransformF().translate(1f, 0f, 0f))
        leftFinger.parent = hand1
        rightFinger.parent = hand2
        val rootBone = NodeDefinition(0, "spine", mutableListOf(hand1, hand2), TrsTransformF())
        hand1.parent = rootBone
        hand2.parent = rootBone
        val model = buildModel(rootBone)

        val rig = ModelRig(
            bones = mapOf(
                "hand" to RigBone(
                    hidden = true,
                    attachments = listOf(Sound(id = "palm")),
                ),
                "finger" to RigBone(
                    pose = RigPose(position = Vec3f(0.5f, 0f, 0f)),
                ),
                "grip" to RigBone(
                    origin = RigBoneOrigin(parent = "hand", offset = Vec3f(0f, -0.25f, 0f)),
                ),
            ),
        )

        ModelPrefabImporter.testModelResolver = { if (it == hydraLoc.toString()) model else null }
        storedPrefabs[rigBaseId] = RigPrefabMigration.convert(hydraLoc, model, rig)

        val secondHandPath = listOf(ScenePathSegment("spine"), ScenePathSegment("hand", 2))
        storedPrefabs[derivedId] = ScenePrefab.of(
            base = rigBaseId.toString(),
            ops = listOf(
                PrefabOp.SetEnabled(secondHandPath, true),
                PrefabOp.SetPose(
                    secondHandPath + ScenePathSegment("finger"),
                    SceneTreeData.writePose(TrsTransformF().translate(3f, 2f, 0f).rotate(15f.deg, Vec3f.Y_AXIS)),
                ),
            ),
        )

        Scene(SceneContext.SERVER).use { scene ->
            val owner = scene.create("hydra")
            owner.setSceneSource(SceneSource(derivedId.toString()))

            val spine = assertNotNull(owner.importedChild(ScenePathSegment("spine")))
            val firstHand = assertNotNull(spine.importedChild(ScenePathSegment("hand", 1)))
            val secondHand = assertNotNull(spine.importedChild(ScenePathSegment("hand", 2)))

            assertFalse(firstHand.enabled)
            assertTrue(secondHand.enabled)
            assertEquals(Sound(id = "palm"), firstHand.component(rigComponentId("palm")))
            assertEquals(Sound(id = "palm"), secondHand.component(rigComponentId("palm")))

            val finger1 = assertNotNull(firstHand.importedChild(ScenePathSegment("finger")))
            val finger2 = assertNotNull(secondHand.importedChild(ScenePathSegment("finger")))
            assertEquals(0.5f, finger1.localTransform.translation.x, 1e-4f)
            assertEquals(1f, finger1.localTransform.translation.y, 1e-4f)
            // Derived prefab overrode finger under hand#2 independently.
            assertEquals(3f, finger2.localTransform.translation.x, 1e-4f)
            assertEquals(2f, finger2.localTransform.translation.y, 1e-4f)

            // Added bone under "hand" lives under hand#1 only.
            assertNotNull(firstHand.importedChild(ScenePathSegment("grip")))
            assertNull(secondHand.importedChild(ScenePathSegment("grip")))
        }
    }

    @Test
    fun `converted rig prefab preserves pending status during async model load and applies queued overrides on publish`() {
        val modelLoc = "$namespace:models/async_rigged.glb".rl
        val rigPrefabId = "$namespace:async_rigged".rl
        val realModel = buildModel(
            NodeDefinition(0, "RightHandItem", mutableListOf(), TrsTransformF().translate(0f, 1f, 0f)),
        )
        val rig = ModelRig(
            attachments = listOf(Sound(id = "async_aura")),
            bones = mapOf(
                "RightHandItem" to RigBone(
                    pose = RigPose(position = Vec3f(0f, 0.5f, 0f)),
                    attachments = listOf(Collider(id = "async_hand_box")),
                ),
                "Tip" to RigBone(
                    origin = RigBoneOrigin(parent = "RightHandItem", offset = Vec3f(0f, 1f, 0f)),
                ),
            ),
        )
        storedPrefabs[rigPrefabId] = RigPrefabMigration.convert(modelLoc, realModel, rig)

        val flow = MutableStateFlow(AssetModel.EMPTY)
        testModelFlowResolver = { if (it == modelLoc.toString()) flow else null }

        val overrideNoteId = UUID.randomUUID()
        val savedOverrideTag = CompoundTag().apply {
            SceneTreeData.writeSource(this, SceneSource(rigPrefabId.toString()))
            put(
                "overrides",
                ListTag().apply {
                    add(
                        CompoundTag().apply {
                            put(
                                "path",
                                NBTFormat.serialize(
                                    SceneTreeData.importedPathSerializer,
                                    listOf(ScenePathSegment("RightHandItem")),
                                ),
                            )
                            put(
                                "components",
                                CompoundTag().apply {
                                    put(
                                        overrideNoteId.toString(),
                                        checkNotNull(SceneComponentData.encode(Sound(id = "user_override"), true)),
                                    )
                                },
                            )
                        },
                    )
                },
            )
        }

        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("async_actor")
            root.setSceneSource(SceneSource(rigPrefabId.toString()))

            assertFalse(root.sourceReady)
            assertTrue(root.hasModelArmature())

            SceneTreeData.apply(root, savedOverrideTag, syncOnly = false)
            assertNotNull(root.unresolvedOverrides)

            flow.value = realModel
            HollowModelManager.notifyModelPublished(modelLoc)

            assertTrue(root.sourceReady)
            assertNull(root.unresolvedOverrides)
            assertEquals(Sound(id = "async_aura"), root.component(rigComponentId("async_aura")))

            val hand = assertNotNull(root.importedChild(ScenePathSegment("RightHandItem")))
            assertEquals(1.5f, hand.localTransform.translation.y, 1e-4f)
            assertNotNull(hand.component(rigComponentId("async_hand_box")) as? Collider)
            assertEquals(Sound(id = "user_override"), hand.component(overrideNoteId))
            val tip = assertNotNull(hand.importedChild(ScenePathSegment("Tip")))
            assertEquals(1f, tip.localTransform.translation.y, 1e-4f)

            val mount = assertNotNull(ClientModelMount.ofRoot(root))
            mount.ensureReady()
            assertEquals(ModelRig.EMPTY, mount.rig)
        }
    }

    private fun SceneObject.walkHierarchy(): List<SceneObject> = buildList {
        fun visit(node: SceneObject) {
            add(node)
            node.physicalChildren.forEach(::visit)
        }
        visit(this@walkHierarchy)
    }
}
