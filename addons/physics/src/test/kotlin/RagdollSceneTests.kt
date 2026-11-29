import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import ru.hollowhorizon.hollowengine.addons.physics.matrixOf
import ru.hollowhorizon.hollowengine.addons.physics.ragdoll.RagdollPlan
import ru.hollowhorizon.hollowengine.addons.physics.ragdoll.RagdollPose
import ru.hollowhorizon.hollowengine.addons.physics.ragdoll.RagdollStateSpec
import ru.hollowhorizon.hollowengine.addons.physics.rig.*
import ru.hollowhorizon.hollowengine.client.models.internal.*
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimationPose
import ru.hollowhorizon.hollowengine.client.render.DebugLines
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.colliders.Collider
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.BoneMask
import ru.hollowhorizon.hollowengine.common.models.LayerBlendMode
import ru.hollowhorizon.hollowengine.common.models.Mesh as MeshComponent
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.models.ModelAssetProvider
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.models.poseIndex
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scene.ScenePathSegment
import ru.hollowhorizon.hollowengine.common.utils.math.*
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene

class RagdollSceneTests {
    @Test
    fun `ragdoll builds and writes its pose directly to scene model nodes`() {
        val tip = NodeDefinition(2, "tip", mutableListOf(), TrsTransformF().translate(0f, 0.5f, 0f))
        val chest = NodeDefinition(1, "chest", mutableListOf(tip), TrsTransformF().translate(0f, 0.5f, 0f))
        val root = NodeDefinition(0, "hips", mutableListOf(chest), TrsTransformF())
        tip.parent = chest
        chest.parent = root
        val model = Model(0, listOf(ModelScene(listOf(root))), emptySet())
        val scene = Scene(object : SceneContext {
            override val side = LogicalSide.SERVER
        })
        val instance = ModelSceneInstance.create(scene.create("owner"), "model", model)
        val target = instance.poseTarget()
        val spec = RagdollStateSpec()
        val plan = requireNotNull(RagdollPlan.build(target, spec, target.mask(BoneMask.full())))
        assertSame(instance.root.children.single(), target.node("hips"))

        val animated = RagdollPose.globals(plan.order, AnimationPose(), HashMap())
        val originalMatrix = animated.getValue(0)
        RagdollPose.globals(plan.order, AnimationPose(), animated)
        assertSame(originalMatrix, animated.getValue(0))
        RagdollPose.globals(plan.order.drop(1), AnimationPose(), animated)
        assertTrue(0 !in animated)
        assertEquals(0.5f, animated.getValue(1).getTranslation().y)
        RagdollPose.globals(plan.order, AnimationPose(), animated)
        val simulated = plan.bones.associate { bone ->
            bone.nodeIndex to (matrixOf(QuatF.IDENTITY, bone.bindPosition + Vec3f(1f, 0f, 0f)) as Mat4f)
        }
        val pose = RagdollPose.write(plan, target, simulated, animated)
        target.apply(pose, LayerBlendMode.Override, 1f)

        plan.bones.forEach { bone ->
            val node = target.poseNodesByIndex.getValue(bone.nodeIndex)
            assertTrue(
                node.worldTransform.getTranslation()
                    .distance(simulated.getValue(bone.nodeIndex).getTranslation()) < 0.001f
            )
        }
        scene.close()
    }

    @Test
    fun `scene component bodies and SceneAddress parent resolve on duplicate model node names`() {
        val leftHand = NodeDefinition(3, "hand", mutableListOf(), TrsTransformF().translate(0f, 1f, 0f))
        val leftArm = NodeDefinition(2, "arm", mutableListOf(leftHand), TrsTransformF().translate(-1f, 0f, 0f))
        val rightHand = NodeDefinition(1, "hand", mutableListOf(), TrsTransformF().translate(0f, 1f, 0f))
        val rightArm = NodeDefinition(0, "arm", mutableListOf(rightHand), TrsTransformF().translate(1f, 0f, 0f))
        leftHand.parent = leftArm
        rightHand.parent = rightArm
        val torso = NodeDefinition(4, "torso", mutableListOf(leftArm, rightArm), TrsTransformF())
        leftArm.parent = torso
        rightArm.parent = torso
        val model = Model(0, listOf(ModelScene(listOf(torso))), emptySet())
        val scene = Scene(object : SceneContext {
            override val side = LogicalSide.SERVER
        })
        val instance = ModelSceneInstance.create(scene.create("owner"), "model", model)
        val target = instance.poseTarget()

        val collider = Collider(id = "body", size = Vec3f(0.2f, 0.3f, 0.2f))
        for (node in instance.poseNodes) {
            node.attach(collider, persistent = false)
            node.attach(RigidBody(), persistent = false)
        }
        val leftArmNode = target.node(SceneAddress(SceneAddress.SELF, listOf(ScenePathSegment("torso"), ScenePathSegment("arm", 2))))!!
        val leftHandNode = target.node(SceneAddress(SceneAddress.SELF, listOf(ScenePathSegment("torso"), ScenePathSegment("arm", 2), ScenePathSegment("hand"))))!!
        val rightHandNode = target.node(SceneAddress.self("torso", "arm", "hand"))!!
        leftHandNode.attach(Joint(parent = leftHandNode.targetAddressOf(leftArmNode)), persistent = false)

        val plan = requireNotNull(RagdollPlan.build(target, RagdollStateSpec(), target.mask(BoneMask.full())))
        val leftHandBone = plan.bones.single { it.nodeIndex == leftHandNode.poseIndex }
        assertEquals(leftArmNode.poseIndex, plan.bones[leftHandBone.parent].nodeIndex)
        assertTrue(rightHandNode.poseIndex in plan.bones.map { it.nodeIndex })
        scene.close()
    }

    @Test
    fun `skinned scene uses source joint indices when building the ragdoll`() {
        val mesh = NodeDefinition(3, "mesh", mutableListOf(), TrsTransformF())
        val spine = NodeDefinition(2, "spine", mutableListOf(mesh), TrsTransformF().translate(0f, 0.5f, 0f))
        val hips = NodeDefinition(1, "hips", mutableListOf(spine), TrsTransformF().translate(0f, 0.5f, 0f))
        val skin = Skin(listOf(1, 2), arrayOf<Mat4f>(MutableMat4f(), MutableMat4f()))
        val root = NodeDefinition(0, "root", mutableListOf(hips), TrsTransformF(), skin = skin)
        mesh.parent = spine
        spine.parent = hips
        hips.parent = root
        val model = Model(0, listOf(ModelScene(listOf(root))), emptySet())
        val scene = Scene(object : SceneContext {
            override val side = LogicalSide.SERVER
        })
        val target = ModelSceneInstance.create(scene.create("owner"), "model", model).poseTarget()

        val plan = requireNotNull(RagdollPlan.build(target, RagdollStateSpec(), target.mask(BoneMask.full())))
        assertEquals(listOf("hips", "spine"), plan.bones.map { it.name })
        scene.close()
    }

    @Test
    fun `ragdoll scene generator uses scene geometry on mounted model nodes`() {
        val primitive = Primitive(
            positions = arrayOf(Vec3f(-0.2f, 0f, -0.2f), Vec3f(0.2f, 0.5f, 0.2f)),
            material = PbrMaterial(),
        )
        val mesh = NodeDefinition(
            1, "mesh", mutableListOf(), TrsTransformF().translate(0f, 1f, 0f), Mesh(listOf(primitive), floatArrayOf())
        )
        val bone = NodeDefinition(0, "arm", mutableListOf(mesh), TrsTransformF())
        mesh.parent = bone
        val assetId = "test:ragdoll_arm.glb"
        val model = Model(0, listOf(ModelScene(listOf(bone))), emptySet())

        ModelPrefabImporter.setProvider(ModelAssetProvider { model }).use {
            Scene(object : SceneContext {
                override val side = LogicalSide.SERVER
            }).use { scene ->
                val owner = scene.create("owner")
                val instance = ModelSceneInstance.create(owner, "model", model)
                val meshNode = instance.poseNodes.single { it.poseName == "mesh" }
                meshNode.attach(MeshComponent(MeshSource.Asset(assetId, "mesh", 0)), persistent = false)

                val armNode = instance.poseNodes.single { it.poseName == "arm" }
                val generated = RagdollSceneGenerator.generate(owner)
                assertTrue(generated.any { it.target === armNode && it.value is RigidBody })
                assertTrue(generated.any { it.target === armNode && it.value is Collider })
            }
        }
    }

    @Test
    fun `ragdoll plan reads components directly from SceneObject`() {
        val bodyDesc = ComponentDescriptor("test:ragdoll_body".rl, RigidBody::class, RigidBody.serializer())
        val jointDesc = ComponentDescriptor("test:ragdoll_joint".rl, Joint::class, Joint.serializer())
        val colDesc = ComponentDescriptor(
            "test:ragdoll_col".rl,
            Collider::class,
            Collider.serializer()
        )
        val regBody = ComponentDescriptorRegistry.descriptorOrNull(RigidBody::class) == null
        val regJoint = ComponentDescriptorRegistry.descriptorOrNull(Joint::class) == null
        val regCol = ComponentDescriptorRegistry.descriptorOrNull(Collider::class) == null
        if (regBody) ComponentDescriptorRegistry.register(bodyDesc)
        if (regJoint) ComponentDescriptorRegistry.register(jointDesc)
        if (regCol) ComponentDescriptorRegistry.register(colDesc)
        try {
            val hand = NodeDefinition(1, "hand", mutableListOf(), TrsTransformF().translate(0f, 1f, 0f))
            val arm = NodeDefinition(0, "arm", mutableListOf(hand), TrsTransformF())
            hand.parent = arm
            val model = Model(0, listOf(ModelScene(listOf(arm))), emptySet())
            val scene = Scene(object : SceneContext {
                override val side = LogicalSide.SERVER
            })
            val instance = ModelSceneInstance.create(scene.create("owner"), "model", model)
            val armNode = instance.poseNodes.single { it.poseName == "arm" }
            val handNode = instance.poseNodes.single { it.poseName == "hand" }
            val collider = Collider(id = "part", size = Vec3f(0.2f, 0.4f, 0.2f))
            armNode.attach(collider)
            armNode.attach(RigidBody())
            handNode.attach(collider)
            handNode.attach(RigidBody())
            handNode.attach(Joint(parent = handNode.targetAddressOf(armNode)))

            val target = instance.poseTarget()
            val plan = requireNotNull(RagdollPlan.build(target, RagdollStateSpec(), target.mask(BoneMask.full())))
            assertEquals(listOf("arm", "hand"), plan.bones.map { it.name })
            assertEquals(listOf(-1, 0), plan.bones.map { it.parent })
            scene.close()
        } finally {
            if (regBody) ComponentDescriptorRegistry.unregisterDescriptor(bodyDesc.id)
            if (regJoint) ComponentDescriptorRegistry.unregisterDescriptor(jointDesc.id)
            if (regCol) ComponentDescriptorRegistry.unregisterDescriptor(colDesc.id)
        }
    }

    @Test
    fun `physics rig overlay draws joints and limits across SceneObject hierarchy`() {
        val bodyDesc = ComponentDescriptor("test:overlay_body".rl, RigidBody::class, RigidBody.serializer())
        val jointDesc = ComponentDescriptor("test:overlay_joint".rl, Joint::class, Joint.serializer())
        val regBody = ComponentDescriptorRegistry.descriptorOrNull(RigidBody::class) == null
        val regJoint = ComponentDescriptorRegistry.descriptorOrNull(Joint::class) == null
        if (regBody) ComponentDescriptorRegistry.register(bodyDesc)
        if (regJoint) ComponentDescriptorRegistry.register(jointDesc)
        try {
            Scene(object : SceneContext {
                override val side = LogicalSide.CLIENT
            }).use { scene ->
                val root = scene.create("root")
                val pelvis = root.create("pelvis").apply {
                    attach(RigidBody())
                }
                val chest = pelvis.create("chest").apply {
                    localTransform.translate(0f, 1.5f, 0f)
                    attach(RigidBody())
                    attach(Joint(limits = JointLimits(x = AxisLimit.of(45f))))
                }
                assertEquals(1.5f, chest.worldTransform.getTranslation().y)

                val points = ArrayList<Vec3f>()
                val consumer = object : VertexConsumer {
                    override fun addVertex(x: Float, y: Float, z: Float): VertexConsumer = apply {
                        points += Vec3f(x, y, z)
                    }

                    override fun setColor(red: Int, green: Int, blue: Int, alpha: Int): VertexConsumer = this
                    override fun setUv(u: Float, v: Float): VertexConsumer = this
                    override fun setUv1(u: Int, v: Int): VertexConsumer = this
                    override fun setUv2(u: Int, v: Int): VertexConsumer = this
                    override fun setNormal(normalX: Float, normalY: Float, normalZ: Float): VertexConsumer = this
                }
                PhysicsRigOverlay.draw(root, DebugLines.Batch(consumer, PoseStack().last()), selected = "chest")
                assertTrue(points.size >= 4, "Joint line plus unlocked limit sector should be drawn")
                assertTrue(points.any { it.distance(Vec3f(0f, 1.5f, 0f)) < 1e-4f })
                assertTrue(points.any { it.distance(Vec3f.ZERO) < 1e-4f })
            }
        } finally {
            if (regBody) ComponentDescriptorRegistry.unregisterDescriptor(bodyDesc.id)
            if (regJoint) ComponentDescriptorRegistry.unregisterDescriptor(jointDesc.id)
        }
    }
}
