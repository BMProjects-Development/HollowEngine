import ru.hollowhorizon.hollowengine.addons.physics.collider.CylinderColliderShape
import ru.hollowhorizon.hollowengine.addons.physics.collider.ProceduralPhysicsColliderFitter
import ru.hollowhorizon.hollowengine.addons.physics.collider.SphereColliderShape
import ru.hollowhorizon.hollowengine.addons.physics.rig.Joint
import ru.hollowhorizon.hollowengine.addons.physics.rig.JointLimits
import ru.hollowhorizon.hollowengine.addons.physics.rig.RagdollSceneGenerator
import ru.hollowhorizon.hollowengine.addons.physics.rig.RigidBody
import ru.hollowhorizon.hollowengine.client.models.internal.*
import ru.hollowhorizon.hollowengine.client.models.internal.rig.ColliderFitters
import ru.hollowhorizon.hollowengine.client.models.internal.rig.GeneratedComponent
import ru.hollowhorizon.hollowengine.common.colliders.BoxShapeSpec
import ru.hollowhorizon.hollowengine.common.colliders.Collider
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.models.ModelAssetProvider
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import kotlin.test.*
import ru.hollowhorizon.hollowengine.client.models.internal.Mesh as AssetMesh
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene
import ru.hollowhorizon.hollowengine.common.models.Mesh as MeshComponent

class RagdollRigGeneratorTests {
    private var nextIndex = 0

    private fun node(
        name: String,
        x: Float = 0f,
        y: Float = 0f,
        z: Float = 0f,
        vararg children: NodeDefinition,
    ): NodeDefinition {
        val node = NodeDefinition(
            index = nextIndex++,
            name = name,
            children = children.toMutableList(),
            transform = TrsTransformF().apply { translate(Vec3f(x, y, z)) },
        )
        children.forEach { it.parent = node }
        return node
    }

    /** A bone holding a cube from [min] to [max] in its own space. */
    private fun bone(
        name: String,
        x: Float,
        y: Float,
        z: Float,
        min: Vec3f,
        max: Vec3f,
        vararg children: NodeDefinition,
    ): NodeDefinition {
        val primitive = Primitive(positions = arrayOf(min, max), material = PbrMaterial())
        val cubes = NodeDefinition(
            index = nextIndex++,
            name = "${name}_cubes",
            children = mutableListOf(),
            transform = TrsTransformF(),
            mesh = AssetMesh(listOf(primitive), floatArrayOf()),
        )
        return node(name, x, y, z, cubes, *children).also { cubes.parent = it }
    }

    private fun withPlayerLikeScene(block: (nodes: Map<String, SceneObject>, generated: List<GeneratedComponent>) -> Unit) {
        nextIndex = 0
        val eye = bone("Eye", 0f, 0.25f, -0.25f, Vec3f(-0.075f, -0.035f, 0f), Vec3f(0.075f, 0.035f, 0.01f))
        val head = bone("Head", 0f, 0.375f, 0f, Vec3f(-0.25f, 0f, -0.25f), Vec3f(0.25f, 0.5f, 0.25f), eye)
        val body = bone("Body", 0f, 0.75f, 0f, Vec3f(-0.25f, 0f, -0.125f), Vec3f(0.25f, 0.375f, 0.125f), head)
        val leg = Vec3f(-0.125f, -0.75f, -0.125f) to Vec3f(0.125f, 0f, 0.125f)
        val leftLeg = bone("LeftLeg", -0.125f, 0.75f, 0f, leg.first, leg.second)
        val rightLeg = bone("RightLeg", 0.125f, 0.75f, 0f, leg.first, leg.second)
        val rootDef = node("Model", 0f, 0f, 0f, body, leftLeg, rightLeg)
        val assetId = "test:player_ragdoll.glb"
        val model = Model(0, listOf(ModelScene(listOf(rootDef))), emptySet())

        ModelPrefabImporter.setProvider(ModelAssetProvider { model }).use {
            Scene(object : SceneContext {
                override val side = LogicalSide.SERVER
            }).use { scene ->
                val owner = scene.create("owner")
                val instance = ModelSceneInstance.create(owner, "model", model)
                val byName = instance.poseNodes.associateBy { it.poseName }
                byName.values.forEach { poseNode ->
                    val def = poseNode.modelSource as? NodeDefinition ?: return@forEach
                    val mesh = def.mesh ?: return@forEach
                    mesh.primitives.forEachIndexed { idx, _ ->
                        poseNode.attach(
                            MeshComponent(MeshSource.Asset(assetId, poseNode.poseName, idx)),
                            persistent = false
                        )
                    }
                }
                block(byName, RagdollSceneGenerator.generate(owner))
            }
        }
    }

    private fun jointParentOf(
        nodes: Map<String, SceneObject>,
        generated: List<GeneratedComponent>,
        name: String,
    ): SceneAddress? {
        val node = nodes.getValue(name)
        return generated.filter { it.target === node }.map { it.value }.filterIsInstance<Joint>().singleOrNull()?.parentAddress
    }

    @Test
    fun `legs hung beside the body under a bare root are joined to the body`() {
        withPlayerLikeScene { nodes, generated ->
            val body = nodes.getValue("Body")
            assertNull(jointParentOf(nodes, generated, "Body"), "The largest body is the root")
            assertEquals(nodes.getValue("LeftLeg").targetAddressOf(body), jointParentOf(nodes, generated, "LeftLeg"))
            assertEquals(nodes.getValue("RightLeg").targetAddressOf(body), jointParentOf(nodes, generated, "RightLeg"))
            assertEquals(nodes.getValue("Head").targetAddressOf(body), jointParentOf(nodes, generated, "Head"))
        }
    }

    @Test
    fun `every body is made of a collider around its geometry`() {
        withPlayerLikeScene { nodes, generated ->
            val byTarget = generated.groupBy({ it.target }, { it.value })
            listOf("Body", "Head", "LeftLeg", "RightLeg").forEach { name ->
                val components = byTarget.getValue(nodes.getValue(name))
                assertTrue(components.any { it is RigidBody }, "$name has a body")
                assertTrue(components.any { it is Collider }, "$name has a collider to be made of")
            }
            val legCollider = byTarget.getValue(nodes.getValue("LeftLeg")).filterIsInstance<Collider>().single()
            assertEquals(BoxShapeSpec, legCollider.shape, "A single cube fills its box, so its collider is the box")
        }
    }

    @Test
    fun `a body set up by hand keeps its joint`() {
        nextIndex = 0
        val head = bone("Head", 0f, 0.375f, 0f, Vec3f(-0.25f, 0f, -0.25f), Vec3f(0.25f, 0.5f, 0.25f))
        val body = bone("Body", 0f, 0.75f, 0f, Vec3f(-0.25f, 0f, -0.125f), Vec3f(0.25f, 0.375f, 0.125f), head)
        val leg = Vec3f(-0.125f, -0.75f, -0.125f) to Vec3f(0.125f, 0f, 0.125f)
        val leftLeg = bone("LeftLeg", -0.125f, 0.75f, 0f, leg.first, leg.second)
        val rightLeg = bone("RightLeg", 0.125f, 0.75f, 0f, leg.first, leg.second)
        val rootDef = node("Model", 0f, 0f, 0f, body, leftLeg, rightLeg)
        val assetId = "test:player_ragdoll_manual.glb"
        val model = Model(0, listOf(ModelScene(listOf(rootDef))), emptySet())

        ModelPrefabImporter.setProvider(ModelAssetProvider { model }).use {
            Scene(object : SceneContext {
                override val side = LogicalSide.SERVER
            }).use { scene ->
                val owner = scene.create("owner")
                val instance = ModelSceneInstance.create(owner, "model", model)
                val byName = instance.poseNodes.associateBy { it.poseName }
                byName.values.forEach { poseNode ->
                    val def = poseNode.modelSource as? NodeDefinition ?: return@forEach
                    val mesh = def.mesh ?: return@forEach
                    mesh.primitives.forEachIndexed { idx, _ ->
                        poseNode.attach(
                            MeshComponent(MeshSource.Asset(assetId, poseNode.poseName, idx)),
                            persistent = false
                        )
                    }
                }
                val leftNode = byName.getValue("LeftLeg")
                val bodyNode = byName.getValue("Body")
                val knee = Joint(
                    parent = leftNode.targetAddressOf(bodyNode),
                    limits = JointLimits.hinge(-130f, 0f)
                )
                leftNode.attach(RigidBody(), persistent = false)
                leftNode.attach(knee, persistent = false)

                val generated = RagdollSceneGenerator.generate(owner)
                assertTrue(
                    generated.none { it.target === leftNode && it.value is RigidBody },
                    "Existing RigidBody skips regeneration"
                )
                assertEquals(knee, leftNode.components.values.filterIsInstance<Joint>().single())
                assertEquals(
                    byName.getValue("RightLeg").targetAddressOf(bodyNode),
                    jointParentOf(byName, generated, "RightLeg")
                )
            }
        }
    }

    @Test
    fun `geometry too thin to have bulk rides on the bone above it`() {
        withPlayerLikeScene { nodes, generated ->
            assertTrue(generated.none { it.target === nodes.getValue("Eye") })
        }
    }

    @Test
    fun `scene ragdoll generator fits physics shapes from procedural Mesh components and addresses parent joints`() {
        val handle =
            ColliderFitters.registerProcedural(ProceduralPhysicsColliderFitter.ID, ProceduralPhysicsColliderFitter)
        try {
            Scene(object : SceneContext {
                override val side = LogicalSide.SERVER
            }).use { scene ->
                val root = scene.create("doll")
                val torso = root.create("torso").apply {
                    localTransform.translate(0f, 1f, 0f)
                    attach(MeshComponent(MeshSource.Procedural(BuiltInMeshIds.CUBE.toString())), persistent = false)
                }
                val head = torso.create("head").apply {
                    localTransform.translate(0f, 0.8f, 0f)
                    attach(MeshComponent(MeshSource.Procedural(BuiltInMeshIds.SPHERE.toString())), persistent = false)
                }
                val limb = torso.create("arm").apply {
                    localTransform.translate(0.7f, 0f, 0f)
                    attach(MeshComponent(MeshSource.Procedural(BuiltInMeshIds.CYLINDER.toString())), persistent = false)
                }
                val foil = head.create("visor").apply {
                    localTransform.translate(0f, 0f, 0.5f)
                    attach(MeshComponent(MeshSource.Procedural(BuiltInMeshIds.PLANE.toString())), persistent = false)
                }

                val generated = RagdollSceneGenerator.generate(root)
                val byTarget = generated.groupBy({ it.target }, { it.value })

                assertNull(byTarget[foil], "Thin procedural planes are excluded from ragdoll bodies")
                val headItems = byTarget.getValue(head)
                val headCollider = headItems.filterIsInstance<Collider>().single()
                assertEquals(SphereColliderShape, headCollider.shape)
                val headJoint = headItems.filterIsInstance<Joint>().single()
                assertEquals(head.targetAddressOf(torso), headJoint.parentAddress)
                assertNotNull(headJoint.parentAddress?.let(head::resolveAddress))

                val armCollider = byTarget.getValue(limb).filterIsInstance<Collider>().single()
                assertTrue(armCollider.shape is CylinderColliderShape)

                val torsoItems = byTarget.getValue(torso)
                assertTrue(torsoItems.any { it is RigidBody })
                assertTrue(torsoItems.none { it is Joint })
            }
        } finally {
            handle.close()
        }
    }
}
