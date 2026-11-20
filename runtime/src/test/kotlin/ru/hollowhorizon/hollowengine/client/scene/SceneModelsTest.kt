package ru.hollowhorizon.hollowengine.client.scene

import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.Model
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshShape
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.models.RigBone
import ru.hollowhorizon.hollowengine.common.models.RigPose
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SceneModelsTest {
    private val modelDescriptor = ComponentDescriptor("test:scene_models_model".rl, Model::class, Model.serializer())
    private val meshDescriptor = ComponentDescriptor("test:scene_models_mesh".rl, Mesh::class, Mesh.serializer())
    private var registeredModel = false
    private var registeredMesh = false

    @BeforeTest
    fun setUp() {
        if (ComponentDescriptorRegistry.descriptorOrNull(Model::class) == null) {
            ComponentDescriptorRegistry.register(modelDescriptor)
            registeredModel = true
        }
        if (ComponentDescriptorRegistry.descriptorOrNull(Mesh::class) == null) {
            ComponentDescriptorRegistry.register(meshDescriptor)
            registeredMesh = true
        }
    }

    @AfterTest
    fun tearDown() {
        if (registeredModel) ComponentDescriptorRegistry.unregisterDescriptor(modelDescriptor.id)
        if (registeredMesh) ComponentDescriptorRegistry.unregisterDescriptor(meshDescriptor.id)
    }

    @Test
    fun `Model component mounts, updates rig in place, remounts on asset change, suspends, and cleans up on detach`() {
        val context = ClientSceneContext()
        Scene(context).use { scene ->
            val node = scene.create("prop")
            val id = node.attach(Model(model = ""))

            val first = assertNotNull(node.modelAttachmentOf(id))
            val mount = first.sceneRoot
            assertSame(node, mount.physicalParent)
            val child = mount.create("marker")

            val updatedRig = ModelRig(bones = mapOf("root" to RigBone(pose = RigPose(position = Vec3f(0f, 1f, 0f)))))
            node.setComponent(id, Model(model = "", rig = updatedRig))
            val afterRig = assertNotNull(node.modelAttachmentOf(id))
            assertSame(first, afterRig)
            assertEquals(updatedRig, afterRig.rig)
            assertSame(child, mount.children.single())

            node.setEnabled(false)
            assertNull(node.modelAttachmentOf(id))
            assertFalse(mount.isRemoved)

            node.setEnabled(true)
            assertSame(first, node.modelAttachmentOf(id))

            // Changing the model asset path unmounts the previous branch and mounts a fresh one.
            node.setComponent(id, Model(model = " "))
            assertTrue(mount.isRemoved)
            val remounted = assertNotNull(node.modelAttachmentOf(id))
            assertNotSame(first, remounted)

            node.detach(id)
            assertNull(node.modelAttachmentOf(id))
            assertTrue(remounted.sceneRoot.isRemoved)
        }
    }

    @Test
    fun `Model component skips recursive model mounts without throwing`() {
        val context = ClientSceneContext()
        Scene(context).use { scene ->
            val root = scene.create("root")
            root.modelMountAsset = "test:models/loop.gltf"
            val id = root.attach(Model(model = "test:models/loop.gltf"))
            assertNull(root.modelAttachmentOf(id))
        }
    }

    @Test
    fun `SceneMeshes computes transformed bounds for active meshes only`() {
        val handle = runCatching { ClientSceneContext.registerSystem(Mesh::class, ::SceneMeshes) }.getOrNull()
        try {
            val context = ClientSceneContext()
            Scene(context).use { scene ->
                val box = scene.create("box")
                box.localTransform.translate(2f, 1f, 0f).scale(2f)
                val id = box.attach(Mesh(MeshShape.CUBE))
                val bounds = assertNotNull(context.meshes?.calculateBounds())
                assertEquals(Vec3f(1f, 0f, -1f), bounds.min)
                assertEquals(Vec3f(3f, 2f, 1f), bounds.max)

                box.setEnabled(false)
                assertNull(context.meshes?.calculateBounds())

                box.setEnabled(true)
                box.detach(id)
                assertNull(context.meshes?.calculateBounds())
            }
        } finally {
            handle?.close()
        }
    }
}
