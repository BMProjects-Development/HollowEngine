package ru.hollowhorizon.hollowengine.client.render

import ru.hollowhorizon.hollowengine.client.models.internal.Mesh
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene
import ru.hollowhorizon.hollowengine.client.models.internal.Skin
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.widgets.SceneViewportState
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SkeletonLayoutTest {
    @Test
    fun `picking follows the same external skeletons as the overlay`() {
        val hand = NodeDefinition(1, "hand", mutableListOf(), TrsTransformF().translate(0f, 1f, 0f))
        val arm = NodeDefinition(0, "arm", mutableListOf(hand), TrsTransformF())
        hand.parent = arm
        val model = Model(0, listOf(ModelScene(listOf(arm))), emptySet())
        Scene(ClientSceneContext()).use { stage ->
            val root = stage.create("stage")
            val viewport = SceneViewportState(initialYaw = 0f, initialPitch = 0f, initialTargetY = 0.5f)
            viewport.viewportWidth = 640f
            viewport.viewportHeight = 360f
            Scene(ClientSceneContext()).use { actor ->
                val body = actor.create("smith")
                ModelSceneInstance.create(body, "body", model)
                assertTrue(viewport.bonesAt(root, 320f, 180f).isEmpty())
                viewport.additionalSkeletons = { listOf(body) }
                assertEquals(actor, viewport.bonesAt(root, 320f, 180f).first().scene)
            }
            assertTrue(viewport.bonesAt(root, 320f, 180f).isEmpty())
        }
    }

    @Test
    fun `skeleton layout spans multiple models nested models and rig added bones on scene hierarchy`() {
        val hand = NodeDefinition(2, "hand", mutableListOf(), TrsTransformF().translate(0f, 1f, 0f))
        val chest = NodeDefinition(1, "chest", mutableListOf(hand), TrsTransformF().translate(0f, 1f, 0f))
        val pelvis = NodeDefinition(0, "pelvis", mutableListOf(chest), TrsTransformF())
        val mesh = NodeDefinition(
            3,
            "skin_mesh",
            mutableListOf(),
            TrsTransformF(),
            mesh = Mesh(emptyList(), floatArrayOf()),
            skin = Skin(listOf(0, 1, 2), arrayOf<Mat4f>(MutableMat4f(), MutableMat4f(), MutableMat4f())),
        )
        hand.parent = chest
        chest.parent = pelvis
        val bodyModel = Model(0, listOf(ModelScene(listOf(pelvis, mesh))), emptySet())

        val blade = NodeDefinition(1, "blade", mutableListOf(), TrsTransformF().translate(0f, 1.5f, 0f))
        val hilt = NodeDefinition(0, "hilt", mutableListOf(blade), TrsTransformF())
        blade.parent = hilt
        val swordModel = Model(0, listOf(ModelScene(listOf(hilt))), emptySet())

        val strap = NodeDefinition(1, "strap", mutableListOf(), TrsTransformF().translate(0f, 0.5f, 0f))
        val pack = NodeDefinition(0, "pack_root", mutableListOf(strap), TrsTransformF())
        strap.parent = pack
        val backpackModel = Model(0, listOf(ModelScene(listOf(pack))), emptySet())

        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("actor")
            val bodyInstance = ModelSceneInstance.create(root, "body", bodyModel)
            val handNode = bodyInstance.poseNodes.single { it.poseName == "hand" }
            val gripNode = handNode.create("weapon_grip").apply { localTransform.translate(1f, 0f, 0f) }
            ModelSceneInstance.create(gripNode, "sword", swordModel)
            val packHolder = root.create("back").apply { localTransform.translate(0f, 1f, -0.5f) }
            ModelSceneInstance.create(packHolder, "backpack", backpackModel)

            val bones = SkeletonLayout.of(root).associateBy { it.name }
            assertTrue("pelvis" in bones)
            assertTrue("chest" in bones)
            assertTrue("hand" in bones)
            assertTrue("hilt" in bones, "Nested model skeleton must appear")
            assertTrue("blade" in bones)
            assertTrue("pack_root" in bones, "Second model skeleton must appear")
            assertTrue("strap" in bones)

            assertEquals(1f, bones.getValue("hilt").head.x, 1e-4f)
            assertEquals(2f, bones.getValue("hilt").head.y, 1e-4f)
            assertEquals(3.5f, bones.getValue("blade").head.y, 1e-4f)
            assertEquals(-0.5f, bones.getValue("pack_root").head.z, 1e-4f)

            handNode.localTransform.rotate(90f.deg, Vec3f.Z_AXIS)
            val rotatedBones = SkeletonLayout.of(root).associateBy { it.name }
            assertEquals(3f, rotatedBones.getValue("hilt").head.y, 1e-4f)
        }
    }
}
