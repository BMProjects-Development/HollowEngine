package ru.hollowhorizon.hollowengine.client.models

import org.joml.Matrix4f
import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.client.models.gltf.*
import ru.hollowhorizon.hollowengine.client.models.internal.Mesh as AssetMesh
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as AssetScene
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.specification
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.DeformationBatch
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MeshInstanceStream
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MeshPose
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticInstance
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.drawBackToFront
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.modelDepth
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.ModelFrustum
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MeshExtent
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.hasPassFor
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.meshExtent
import ru.hollowhorizon.hollowengine.client.models.internal.v2.MeshSurface
import ru.hollowhorizon.hollowengine.client.models.internal.v2.ClientMesh
import ru.hollowhorizon.hollowengine.client.render.RenderView
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.modelSamplers
import ru.hollowhorizon.hollowengine.client.models.internal.v2.resolve
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneFieldSync
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MatrixArrayOrder
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec4f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec4i
import ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities.setMaterial
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmitterSpec
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.*

class ModelSurfaceTest {
    @Test
    fun inactiveMeshFollowsSourceChangesWithinTheSameMount() {
        TestComponentTypes().use { types ->
            types.register(Mesh::class)
            types.register(MaterialInstance::class)
            val first = Primitive(material = PbrMaterial(name = "body"))
            val second = Primitive(material = PbrMaterial(name = "eyes"))
            val definition = NodeDefinition(0, "head", mutableListOf(), TrsTransformF(),
                mesh = AssetMesh(listOf(first, second), floatArrayOf()))
            renderModel(definition).use { mount ->
                val bone = mount.nodes.single()
                val id = assetMeshComponentId(0)
                val mesh = assertIs<ClientMesh>(bone.component(id))
                val original = assertIs<MeshSource.Asset>(mesh.source)
                assertSame(first, mesh.renderSurface()?.primitive)
                bone.setComponentEnabled(id, false)
                mesh.source = original.copy(primitive = 1)
                val changed = assertNotNull(mesh.renderSurface())
                assertSame(second, changed.primitive)
                assertSame(changed, mesh.renderSurface())
                mesh.source = MeshSource.Procedural()
                assertNull(mesh.renderSurface()?.sharedSlot)
                mesh.source = original
                bone.setComponentEnabled(id, true)
                assertSame(first, mesh.renderSurface()?.primitive)
            }
        }
    }

    @Test
    fun templateSurfacesHonorModifiersAndDisabledAncestors() {
        TestComponentTypes().use { types ->
            types.register(VfxEmitterSpec::class)
            types.register(Mesh::class)
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("emitter")
                val emitter = root.attach(VfxEmitterSpec())
                val child = root.create("cube")
                val id = child.attach(Mesh())
                val surface = assertNotNull(assertIs<ClientMesh>(child.component(id)).renderSurface())
                assertFalse(surface.isVisible)
                assertTrue(surface.isInstanceVisible)
                val modifier = Any()
                surface.setSuppressedBy(modifier, true)
                assertFalse(surface.isInstanceVisible)
                surface.setSuppressedBy(modifier, false)
                assertTrue(surface.isInstanceVisible)
                root.setComponentEnabled(emitter, false)
                assertFalse(surface.isInstanceVisible)
            }
        }
    }

    @Test
    fun meshStretchUsesLocalAxesAndPreservesInstancePositions() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val primitive = Primitive(material = PbrMaterial())
            val surface = MeshSurface(primitive, scene.create("arm"), primitive.material, ::emptyMap)
            val stream = MeshInstanceStream(2, Matrix4f())
            val transforms = listOf(Matrix4f().translation(2f, 3f, 4f), Matrix4f().translation(-3f, 0f, 1f).rotateZ(0.7f))
            transforms.forEachIndexed { index, matrix ->
                matrix.get(stream.transforms, index * StaticInstance.MATRIX_FLOATS)
            }
            surface.setStretchScale(Vec3f(2f, 3f, 0.5f))
            surface.applyStretch(stream)
            transforms.forEachIndexed { index, matrix ->
                val actual = Matrix4f().set(stream.transforms, index * StaticInstance.MATRIX_FLOATS)
                assertEquals(matrix.scale(2f, 3f, 0.5f), actual)
            }
        }
    }

    @Test
    fun `external mesh uses shared static geometry before and after the asset releases CPU buffers`() {
        val primitive = Primitive(positions = arrayOf(Vec3f.ZERO, Vec3f.ONES), material = PbrMaterial())
        val model = asset(primitive)
        val source = MeshSource.Asset("test:arm.gltf", "arm", 0)
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val owner = scene.create("copy")
            fun bind() = assertNotNull(MeshSurface.external(model, source, owner, UUID.randomUUID()))
            val before = bind()
            assertSame(model, before.sharedSlot?.model)
            assertEquals(7, before.sharedSlot?.nodeIndex)
            assertNotNull(primitive.positions)
            primitive.releaseCpu()
            val after = bind()
            assertSame(model, after.sharedSlot?.model)
            assertEquals(7, after.sharedSlot?.nodeIndex)
            assertSame(before.primitive, after.primitive)
            assertNull(after.primitive.positions)
            assertNull(MeshSurface.external(model, source.copy(primitive = 1), owner, UUID.randomUUID()))
        }
    }

    @Test
    fun `external skinned primitive has a complete bind pose without an armature`() {
        val primitive = Primitive(
            positions = arrayOf(Vec3f.ZERO),
            joints = arrayOf(Vec4i(0, 1, 0, 0)),
            jointWeights = arrayOf(Vec4f(0.5f, 0.5f, 0f, 0f)),
            material = PbrMaterial(),
        ).also { it.jointCount = 2 }
        val model = asset(primitive)
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val owner = scene.create("copy")
            val source = MeshSource.Asset("test:hand.gltf", "arm", 0)
            val mesh = assertNotNull(MeshSurface.external(model, source, owner, UUID.randomUUID()))
            assertNull(mesh.sharedSlot)
            val joints = assertNotNull(MeshPose(mesh).joints)
            assertEquals(32, joints.size)
            repeat(2) { assertEquals(Mat4f.IDENTITY, Mat4f.fromArray(joints, it * 16, MatrixArrayOrder.ROW_MAJOR)) }
        }
    }

    @Test
    fun `queued pose retains the original joint order and values when animation advances`() {
        val primitive = Primitive(
            positions = arrayOf(Vec3f.ZERO),
            joints = arrayOf(Vec4i(0, 1, 0, 0)),
            jointWeights = arrayOf(Vec4f(0.5f, 0.5f, 0f, 0f)),
            material = PbrMaterial(),
        ).also { it.jointCount = 2 }
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val joint = MutableMat4f().translate(1f, 2f, 3f)
            val mesh = MeshSurface(
                primitive, scene.create("hand"), primitive.material, ::emptyMap,
                customSkinMatrices = { arrayOf(Mat4f.IDENTITY, joint) },
            )
            val expected = Mat4f(joint)
            val data = assertNotNull(MeshPose(mesh).joints)
            joint.setIdentity()
            assertEquals(Mat4f.IDENTITY, Mat4f.fromArray(data, 0, MatrixArrayOrder.ROW_MAJOR))
            assertEquals(expected, Mat4f.fromArray(data, 16, MatrixArrayOrder.ROW_MAJOR))
        }
    }

    private fun asset(primitive: Primitive): AssetModel {
        val mesh = AssetMesh(listOf(primitive), floatArrayOf())
        val node = NodeDefinition(7, "arm", mutableListOf(), TrsTransformF(), mesh = mesh)
        return AssetModel(0, listOf(AssetScene(listOf(node))), listOf(primitive.material))
    }

    @Test
    fun `vertex displacement bypasses both primitive and host culling until graph reload`() {
        val graph = "test:materials/offset.material"
        val still = ShaderNodeLibrary.defaultSurface()
        val output = assertNotNull(still.materialOutput)
        val displacement = ShaderGraphLink("source", "Offset", output.id, SurfaceOutputs.VERTEX_OFFSET)
        val moved = still.copy(links = still.links + displacement)
        assertTrue(still.copy(nodes = listOf(output.copy(values = mapOf(
            SurfaceOutputs.VERTEX_OFFSET to listOf(-4f, 0f, 0f),
        )))).hasVertexOffset())
        try {
            TestComponentTypes().use { types ->
                types.register(Mesh::class)
                types.register(MaterialInstance::class)
                Scene(SceneContext.SERVER).use { scene ->
                    val node = scene.create("offset")
                    val instance = MaterialInstance(material = MaterialSpec(graph))
                    node.attach(instance)
                    val id = node.attach(Mesh(material = MaterialRef.Instance(node.componentAddressOf(instance))))
                    val base = PbrMaterial()
                    val primitive = Primitive(positions = arrayOf(Vec3f.ZERO, Vec3f.ONES), material = base)
                    val surface = MeshSurface(primitive, node, base, ::emptyMap, id)
                    val matrix = Matrix4f().translation(4f, 0f, 0f)
                    val frustum = ModelFrustum().apply { set(Matrix4f(), Matrix4f()) }
                    val views = listOf(false, true).map { RenderView(Matrix4f(), Matrix4f(), isShadow = it) }
                    val visible = frustum.boundsVisible(surface, matrix)
                    assertFalse(visible)
                    ShaderMaterials.changed(graph, moved)
                    assertEquals(MeshExtent.DISPLACED, scene.meshExtent(includeVolumes = false))
                    for (view in views) assertTrue(surface.hasPassFor(view, visible))
                    ShaderMaterials.changed(graph, still)
                    assertEquals(MeshExtent.BOUNDED, scene.meshExtent(includeVolumes = true))
                    for (view in views) assertFalse(surface.hasPassFor(view, visible))
                }
            }
        } finally {
            ShaderMaterials.changed(graph, null)
        }
    }

    @Test
    fun `compacted vanilla sampler tables never put overlay or lightmap on the albedo unit`() {
        val full = modelSamplers(listOf("Sampler0", "Sampler1", "Sampler2"), listOf(4, 6, 8))
        assertEquals(mapOf(4 to 0, 6 to 1, 8 to 2), full.assignments)
        assertNull(full.afterApply)
        val constant = modelSamplers(listOf("Sampler1", "Sampler2"), listOf(4, 6))
        assertEquals(mapOf(4 to 1, 6 to 2), constant.assignments)
        assertEquals(setOf(0, 1, 2), constant.reserved)
        assertNotNull(constant.afterApply)
        val noOverlay = modelSamplers(listOf("Sampler0", "Sampler2"), listOf(6, 8))
        assertEquals(mapOf(6 to 0, 8 to 2), noOverlay.assignments)
    }

    @Test
    fun `a deformation batch never overwrites a previous pose before drawing it`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val owner = scene.create("model")
            val material = PbrMaterial()
            val primitive = Primitive(material = material, morphTargets = listOf(emptyMap()))
            fun surface(source: Primitive) = MeshSurface(source, owner, material, ::emptyMap)
            val first = MeshPose(surface(primitive))
            val instance = surface(primitive)
            instance.morphWeights[0] = 1f
            val second = MeshPose(instance)
            instance.morphWeights[0] = 0f
            assertEquals(1f, second.weights[0])

            val batch = DeformationBatch()
            val uploads = mutableListOf<MeshPose>()
            assertTrue(batch.include(first))
            assertTrue(batch.include(first))
            assertTrue(batch.include(null))
            assertFalse(batch.include(second))
            batch.consume { uploads += it }
            assertTrue(batch.include(first))
            batch.consume { uploads += it }
            assertEquals(listOf(first), uploads)
            assertTrue(batch.include(second))
            batch.consume { uploads += it }
            assertEquals(listOf(first, second), uploads)
        }
    }

    @Test
    fun `translucent batches split around nearer materials and blend with standalone geometry`() {
        data class Draw(val key: String?, val depth: Float)
        val far = modelDepth(Matrix4f().translation(0f, 0f, -6f), Vec3f(0f, 0f, -2f))
        val near = modelDepth(Matrix4f().translation(100f, 0f, -2f), Vec3f.ZERO)
        val draws = mutableListOf(Draw("glass", near), Draw("glass", far), Draw("glass", 7f),
            Draw(null, 6f), Draw("water", 4f), Draw("water", 2f))
        val output = mutableListOf<Pair<String?, List<Float>>>()
        drawBackToFront(draws, Draw::depth, Draw::key) { key, group ->
            output += key to group.map { it.depth }
        }
        assertEquals(listOf(
            "glass" to listOf(8f, 7f), null to listOf(6f), "water" to listOf(4f),
            "glass" to listOf(2f), "water" to listOf(2f),
        ), output)
    }

    @Test
    fun `draw data snapshots colors and overrides inherited render state`() {
        val tint = Color(1f, 0.6f, 0f, 0.5f)
        val textures = mutableMapOf(
            "Albedo" to TextureSource.Asset("pack:textures/gold.png"),
            "NormalMap" to TextureSource.Asset("pack:textures/gold_n.png"),
            "SpecularMap" to TextureSource.Asset("pack:textures/gold_s.png"),
        )
        val full = MaterialSpec(
            textures = textures,
            colors = mapOf("Tint" to tint, "Emission" to Color.WHITE),
            state = MaterialState(MaterialBlend.ADDITIVE, cull = false, depthTest = false, castShadow = false),
        ).resolve(PbrMaterial())
        textures.clear()
        assertEquals(TextureSource.Asset("pack:textures/gold.png"), full.surface.textures["Albedo"])
        assertEquals(ModelTexture.of("pack:textures/gold.png".rl), full.texture)
        assertEquals("pack:textures/gold_n.png".rl, full.normalTexture)
        assertEquals("pack:textures/gold_s.png".rl, full.specularTexture)
        assertEquals(tint, full.color)
        assertEquals(MaterialBlend.ADDITIVE, full.blend)
        assertTrue(full.doubleSided)
        assertFalse(full.emissive)
        assertTrue(full.isTranslucent)
        assertFalse(full.depthTest)
        assertFalse(full.depthWrite)
        assertFalse(full.castShadow)
        val faded = full.forDraw(0.5f, wireframe = false)
        assertEquals(0.25f, faded.color.a)
        assertEquals(faded.color, faded.surface.colors["Tint"])
        val minimal = MaterialSpec(textures = mapOf("Albedo" to TextureSource.Asset("minecraft:textures/block/stone.png"))).resolve(PbrMaterial())
        assertEquals(ModelTexture.of("minecraft:textures/block/stone.png".rl), minimal.texture)
        assertEquals(PbrMaterial.MISSING_NORMAL, minimal.normalTexture)
        assertEquals(PbrMaterial.MISSING_SPECULAR, minimal.specularTexture)
        assertEquals(MaterialBlend.OPAQUE, minimal.blend)
        assertFalse(minimal.doubleSided)
        assertFalse(minimal.emissive)
        assertFalse(minimal.isTranslucent)
    }

    @Test
    fun `resource graphs supply maps and render settings and can be overridden without mutation`(@TempDir root: Path) {
        val id = "pack:materials/nested/glass.material".rl
        val file = root.resolve(EngineAssets.projectPath(id))
        file.parent.createDirectories()
        val graph = ShaderGraph(
            state = MaterialState(MaterialBlend.BLEND, cull = false),
            properties = listOf(ShaderGraphProperty("Albedo", ShaderType.TEXTURE, texture = "pack:textures/glass.png")),
        )
        file.writeText(ShaderGraphFormat.write(graph))
        EngineAssets.overrideProjectRoot(root).use {
            try {
                ShaderMaterials.refresh(listOf(id))
                val spec = MaterialSpec(graph = id.toString())
                val glass = spec.resolve(PbrMaterial())
                assertEquals(ModelTexture.of("pack:textures/glass.png".rl), glass.texture)
                assertEquals(MaterialBlend.BLEND, glass.blend)
                assertTrue(glass.doubleSided)
                val overridden = spec.copy(state = MaterialState(cull = true)).resolve(PbrMaterial())
                assertFalse(overridden.doubleSided)
                assertTrue(spec.resolve(PbrMaterial()).doubleSided)
                file.writeText(ShaderGraphFormat.write(graph.copy(state = MaterialState(MaterialBlend.ADDITIVE))))
                ShaderMaterials.refresh(listOf(id))
                assertEquals(MaterialBlend.ADDITIVE, spec.resolve(PbrMaterial()).blend)
            } finally {
                ShaderMaterials.changed(id.toString(), null)
            }
        }
    }

    @Test
    fun `server gltf import retains material factors and references without uploading images`() {
        val file = GltfFile.fromJson("""{
          "asset":{"version":"2.0"}, "scenes":[{"nodes":[]}],
          "images":[{"uri":"test:images/pbr.png"}],"textures":[{"source":0}],
          "materials":[{"name":"skin","alphaMode":"MASK","alphaCutoff":0.42,
            "pbrMetallicRoughness":{"metallicFactor":0.35,"roughnessFactor":0.7,"metallicRoughnessTexture":{"index":0}},
            "emissiveFactor":[1,0,0],"emissiveTexture":{"index":0},"occlusionTexture":{"index":0},
            "extensions":{"KHR_materials_emissive_strength":{"emissiveStrength":3.5}}}]
        }""")
        file.updateReferences()
        val model = GltfModelLoader.load(file, "test:hero.gltf".rl, LogicalSide.SERVER)
        val material = model.materials.single()
        assertEquals(MaterialBlend.OPAQUE, material.blend)
        assertEquals(0.42f, material.alphaCutoff)
        assertFalse(material.emissive)
        val spec = material.specification()
        assertEquals(0.35f, spec.arguments["Metallic"])
        assertEquals(0.7f, spec.arguments["Roughness"])
        assertEquals(Color(1f, 0f, 0f), spec.colors["Emission"])
        assertEquals(3.5f, spec.arguments["EmissionStrength"])
        for (name in listOf("OcclusionMap", "EmissionMap", "MetallicRoughnessMap")) {
            assertEquals(TextureSource.Asset("test:images/pbr.png"), spec.textures[name])
        }
        assertFalse("SpecularMap" in spec.textures)
    }

    @Test
    fun `inline and shared parameter schemas preserve HDR colors and player texture presets`() {
        val tint = Color(3f, 0.6f, 1f, 0.25f)
        val spec = MaterialSpec(colors = mapOf("Tint" to tint), textures = mapOf("Albedo" to TextureSource.Asset("#skin:Alex")))
        val inline = Mesh(material = MaterialRef.Inline(spec))
        val shared = MaterialInstance("example", spec)
        TestComponentTypes().use { types ->
            types.register(Mesh::class)
            types.register(MaterialInstance::class)
            for ((source, prefix) in listOf(inline to "material.material", shared to "material")) {
                val encoded = assertNotNull(SceneComponentData.encode(source, enabled = true, syncOnly = true))
                val decoded = SceneComponentData.readPrefab(encoded).data
                val color = "$prefix.colors.Tint"
                val texture = "$prefix.textures.Albedo"
                assertContentEquals(floatArrayOf(3f, 0.6f, 1f, 0.25f), ComponentFields.read(decoded, color))
                assertNotNull(ComponentFields.readDiscrete(decoded, texture))
                val track = PropertyAnimationTrack(property = color, curves = listOf(
                    TrackCurve(channel = 2, keys = listOf(CurveKey(value = 0.5f))),
                ))
                val edited = assertNotNull(ComponentFields.drive(decoded, color, 0f, track, 1f))
                assertContentEquals(floatArrayOf(3f, 0.6f, 0.5f, 0.25f), ComponentFields.read(edited, color))
                assertEquals(ComponentFields.readDiscrete(decoded, texture), ComponentFields.readDiscrete(edited, texture))
            }
        }
        val mapped = spec.copy(textures = spec.textures + ("Spark" to TextureSource.Asset("#cape:Alex"))).resolve(PbrMaterial())
        assertEquals(ModelTexture.Preset("#skin:Alex"), mapped.texture)
        assertEquals(ModelTexture.Preset("#cape:Alex"), mapped.maps["Spark"])
    }

    @Test
    fun `animated properties do not erase a queued server edit to another parameter`() {
        TestComponentTypes().use { types ->
            types.register(MaterialInstance::class)
            Scene(SceneContext.SERVER).use { server ->
                val root = server.create("model")
                val instance = MaterialInstance("body", MaterialSpec(arguments = mapOf("Heat" to 0f)))
                val id = root.attach(instance)
                val queue = SceneFieldSync()
                server.onChanged.register { queue.record(it) }
                Scene(SceneContext.CLIENT_DATA).use { client ->
                    val mirror = client.create("model")
                    queue.baseline(root).applyTo(mirror)
                    val replica = assertIs<MaterialInstance>(mirror.component(id))
                    root.setMaterial("body", instance.material.copy(colors = mapOf("Tint" to Color.BLACK)))
                    val track = PropertyAnimationTrack(componentId = id, property = "material.arguments.Heat",
                        curves = listOf(TrackCurve(channel = 0, keys = listOf(CurveKey(value = 2f)))))
                    val clip = AnimationAsset(duration = 4f, properties = listOf(track))
                    val player = AnimationScenePlayer()
                    player.apply(root, null, listOf(AnimationMoment(clip, 2f, 1f)))
                    assertEquals(2f, instance.material.arguments["Heat"])
                    assertNotNull(queue.drain(root)).applyTo(mirror)
                    assertEquals(0f, replica.material.arguments["Heat"])
                    assertEquals(Color.BLACK, replica.material.colors["Tint"])
                    player.clear()
                }
            }
        }
    }

    @Test
    fun `material tracks sample named channels locally and release only animated values`() {
        TestComponentTypes().use { types ->
            types.register(MaterialInstance::class)
            Scene(SceneContext.SERVER_DATA).use { scene ->
                val root = scene.create("model")
                val instance = MaterialInstance("body", MaterialSpec(arguments = mapOf("Heat" to 0f)))
                val id = root.attach(instance)
                val track = PropertyAnimationTrack(componentId = id, property = "material.arguments.Heat",
                    curves = listOf(TrackCurve(channel = 0, keys = listOf(CurveKey(value = 2f)))))
                val clip = AnimationAsset(duration = 4f, properties = listOf(track))
                val player = AnimationScenePlayer()
                player.apply(root, null, listOf(AnimationMoment(clip, 2f, 1f)))
                assertEquals(2f, instance.material.arguments["Heat"])
                assertEquals(2f, root.componentSet.entry(id)?.clipClock?.seconds)
                instance.material = instance.material.copy(colors = mapOf("Tint" to Color.BLACK))
                player.clear()
                assertEquals(0f, instance.material.arguments["Heat"])
                assertEquals(Color.BLACK, instance.material.colors["Tint"])
                assertNull(root.componentSet.entry(id)?.clipClock?.seconds)
            }
        }
    }
}
