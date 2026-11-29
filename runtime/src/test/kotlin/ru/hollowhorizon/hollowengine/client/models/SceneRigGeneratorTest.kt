package ru.hollowhorizon.hollowengine.client.models

import ru.hollowhorizon.hollowengine.client.models.internal.Mesh
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.rig.BoneGeometry
import ru.hollowhorizon.hollowengine.client.models.internal.rig.ColliderFitters
import ru.hollowhorizon.hollowengine.client.models.internal.rig.ColliderSceneGenerator
import ru.hollowhorizon.hollowengine.common.colliders.Collider
import ru.hollowhorizon.hollowengine.common.colliders.ColliderShapeSpec
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.Mesh as MeshComponent
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.models.ModelAssetProvider
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene

class SceneRigGeneratorTest {
    @Test
    fun `collider generator measures scene geometry in the same bone space`() {
        val primitive = Primitive(
            positions = arrayOf(Vec3f(-0.2f, 0f, -0.2f), Vec3f(0.2f, 0.5f, 0.2f)),
            material = PbrMaterial(),
        )
        val mesh = NodeDefinition(1, "mesh", mutableListOf(), TrsTransformF().translate(0f, 1f, 0f), Mesh(listOf(primitive), floatArrayOf()))
        val bone = NodeDefinition(0, "arm", mutableListOf(mesh), TrsTransformF().translate(3f, 0f, 0f))
        mesh.parent = bone
        val assetId = "test:scene_bone_space.glb"
        val model = Model(0, listOf(ModelScene(listOf(bone))), emptySet())

        ModelPrefabImporter.setProvider(ModelAssetProvider { model }).use {
            Scene(object : SceneContext { override val side = LogicalSide.SERVER }).use { scene ->
                val owner = scene.create("owner")
                val instance = ModelSceneInstance.create(owner, "model", model)
                val meshNode = instance.poseNodes.single { it.poseName == "mesh" }
                meshNode.attach(MeshComponent(MeshSource.Asset(assetId, "mesh", 0)), persistent = false)

                val generated = ColliderSceneGenerator.generate(owner)
                val armCollider = generated.single { it.target.poseName == "arm" }.value as Collider
                assertEquals(Vec3f(0f, 1.25f, 0f), armCollider.offset)
                val globals = BoneGeometry.bindGlobalsOf(instance.poseNodes.reversed())
                assertEquals(Vec3f(3f, 1f, 0f), globals.getValue(1).getTranslation())
            }
        }
    }

    @Test
    fun `scene collider generator reads procedural and asset Mesh components and skips disabled or covered nodes`() {
        val markerShape = object : ColliderShapeSpec() {}
        val handle = ColliderFitters.registerProcedural("test:sphere_marker") { meshId, _ ->
            if (meshId == BuiltInMeshIds.SPHERE) markerShape else null
        }
        try {
            val primitive = Primitive(
                positions = arrayOf(Vec3f(-0.2f, 0f, -0.2f), Vec3f(0.2f, 0.5f, 0.2f)),
                material = PbrMaterial(),
            )
            val meshDef = NodeDefinition(1, "mesh", mutableListOf(), TrsTransformF().translate(0f, 1f, 0f), Mesh(listOf(primitive), floatArrayOf()))
            val boneDef = NodeDefinition(0, "arm", mutableListOf(meshDef), TrsTransformF().translate(3f, 0f, 0f))
            meshDef.parent = boneDef
            val assetModel = Model(0, listOf(ModelScene(listOf(boneDef))), emptySet())

            Scene(object : SceneContext { override val side = LogicalSide.SERVER }).use { scene ->
                val root = scene.create("root")
                val cubeNode = root.create("crate").apply {
                    attach(MeshComponent(MeshSource.Procedural(BuiltInMeshIds.CUBE.toString())), persistent = false)
                }
                val sphereNode = root.create("orb").apply {
                    attach(MeshComponent(MeshSource.Procedural(BuiltInMeshIds.SPHERE.toString())), persistent = false)
                }
                val disabledMeshNode = root.create("hidden").apply {
                    val meshId = attach(MeshComponent(MeshSource.Procedural(BuiltInMeshIds.CUBE.toString())), persistent = false)
                    setComponentEnabled(meshId, false)
                }
                val alreadyCovered = root.create("covered").apply {
                    attach(MeshComponent(MeshSource.Procedural(BuiltInMeshIds.CUBE.toString())), persistent = false)
                    attach(Collider(id = "crate"), persistent = false)
                }

                val modelHolder = root.create("prop")
                val instance = ModelSceneInstance.create(modelHolder, "arm_prop", assetModel)
                val armNode = instance.poseNodes.single { it.poseName == "arm" }
                val childMeshNode = instance.poseNodes.single { it.poseName == "mesh" }
                childMeshNode.attach(MeshComponent(MeshSource.Asset("test:arm_prop.glb", "mesh", 0)), persistent = false)

                val generated = ColliderSceneGenerator.generate(root).associateBy { it.target }
                assertEquals(setOf(cubeNode, sphereNode, armNode), generated.keys)
                assertTrue(disabledMeshNode !in generated)
                assertTrue(alreadyCovered !in generated)

                val cubeCollider = generated.getValue(cubeNode).value as Collider
                assertEquals("crate2", cubeCollider.id)
                assertEquals(Vec3f.ONES, cubeCollider.size)

                val sphereCollider = generated.getValue(sphereNode).value as Collider
                assertEquals("orb", sphereCollider.id)
                assertTrue(sphereCollider.shape === markerShape)

                val armCollider = generated.getValue(armNode).value as Collider
                assertEquals(Vec3f(0f, 1.25f, 0f), armCollider.offset)
            }
        } finally {
            handle.close()
        }
    }
}
