package ru.hollowhorizon.hollowengine.client.vfx

import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.scene.SceneComponentData
import ru.hollowhorizon.hollowengine.common.scene.SceneEdit
import ru.hollowhorizon.hollowengine.common.scene.applyTo
import ru.hollowhorizon.hollowengine.common.scene.editComponentData
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxEffect
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmission
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmitterSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat
import ru.hollowhorizon.hollowengine.common.vfx.VfxGroupSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxKey
import ru.hollowhorizon.hollowengine.common.vfx.VfxPlaneSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxProperty
import ru.hollowhorizon.hollowengine.common.vfx.VfxSpawn
import ru.hollowhorizon.hollowengine.common.vfx.VfxTimelineSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxTrack
import ru.hollowhorizon.hollowengine.common.vfx.VfxTrackCurve
import ru.hollowhorizon.hollowengine.common.vfx.VfxTransform
import ru.hollowhorizon.hollowengine.common.vfx.VfxValue
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class VfxSceneHierarchyTest {
    private val meshType = "test:effect_mesh".rl

    @BeforeTest
    fun registerMesh() {
        ComponentDescriptorRegistry.register(ComponentDescriptor(meshType, Mesh::class, Mesh.serializer()))
    }

    @AfterTest
    fun unregisterMesh() {
        ComponentDescriptorRegistry.unregisterDescriptor(meshType)
    }

    @Test
    fun `a legacy asset resolves its timeline and draws through the scene transform`() {
        val group = VfxGroupSpec(
            id = "group",
            transform = VfxTransform(scale = Vec3f(2f, 1f, 1f)),
            children = listOf(VfxPlaneSpec(id = "plane", transform = VfxTransform(rotation = Vec3f(0f, 0f, 45f)))),
        )
        val track = VfxTrack("plane", VfxProperty.POSITION, listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 3f)))))
        val effect = VfxEffect(nodes = listOf(group), timeline = VfxTimelineSpec(tracks = listOf(track)))
        val instance = VfxInstance(VfxFormat.read(VfxFormat.write(effect)), "scene-test")

        instance.update(0f)
        val parent = checkNotNull(instance.node("group"))
        val plane = checkNotNull(instance.node("plane"))
        val owner = plane.sceneObject
        val address = owner.address
        assertSame(parent.sceneObject, owner.parent)
        assertSame(plane, instance.node(address))
        assertEquals(6f, plane.frame.matrix.m03)
        assertEquals(0f, owner.localTransform.translation.x)
        val version = owner.worldVersion
        val draws = VfxDrawList()
        instance.collect(draws, Matrix4f())
        assertEquals(plane.frame.matrix.copyTo(Matrix4f()), draws.quads.single().batch.matrix)
        val binding = assertNotNull(VfxBranch.meshBinding(owner))
        val mesh = owner.component(binding) as Mesh
        assertEquals(BuiltInMeshIds.PLANE, mesh.meshId)
        val edit = SceneEdit.Component(
            owner.address, binding, owner.editComponentData(binding, syncOnly = false),
            SceneComponentData.encode(mesh.copy(source = MeshSource.Procedural(BuiltInMeshIds.CUBE.toString())), enabled = true),
        )
        assertTrue(edit.applyTo(instance.sceneRoot))
        draws.clear()
        instance.collect(draws, Matrix4f())
        assertTrue(draws.quads.isEmpty())
        assertEquals(BuiltInMeshIds.CUBE, draws.meshes.single().geometry.id)
        assertTrue(edit.inverse().applyTo(instance.sceneRoot))
        assertEquals(BuiltInMeshIds.PLANE, (owner.component(binding) as Mesh).meshId)

        val stableRevision = owner.scene.revision
        instance.update(0f)
        assertEquals(version, owner.worldVersion)
        assertEquals(stableRevision, owner.scene.revision)
        val moved = group.copy(transform = group.transform.copy(position = Vec3f(2f, 0f, 0f)))
        assertTrue(instance.adoptPlacement(effect.copy(nodes = listOf(moved))))
        assertSame(owner, instance.node(address)?.sceneObject)
        assertEquals(8f, plane.frame.matrix.m03)
    }

    @Test
    fun `disabling a group pauses its emitter and particles keep a single template node`() {
        val emitter = VfxEmitterSpec(
            id = "emitter",
            emission = VfxEmission(rate = VfxValue.Const(20f), maxParticles = 128),
            spawn = VfxSpawn(lifetime = VfxValue.Const(3f)),
            children = listOf(VfxPlaneSpec(id = "plane")),
        )
        val group = VfxGroupSpec(id = "group", children = listOf(emitter))
        val effect = VfxEffect(nodes = listOf(group))
        val instance = VfxInstance(effect, "scene-particles")
        instance.update(0.25f)
        val runtime = checkNotNull(instance.node("emitter"))
        val plane = checkNotNull(instance.node("plane"))
        val particleCount = instance.particleCount
        assertTrue(particleCount > 0)
        assertSame(runtime.sceneObject, plane.sceneObject.parent)
        assertSame(plane.sceneObject, runtime.sceneObject.children.single())
        assertEquals(3, instance.allNodes.size)

        val disabled = effect.copy(nodes = listOf(group.copy(enabled = false)))
        assertTrue(instance.adoptPlacement(disabled))
        assertFalse(plane.isActive)
        val age = checkNotNull(runtime.emitter).age
        instance.update(0.5f)
        assertEquals(age, runtime.emitter?.age)
        assertEquals(particleCount, instance.particleCount)
        assertTrue(instance.adoptPlacement(effect))
        instance.update(0.5f)
        assertTrue(instance.particleCount > particleCount)
        assertEquals(3, instance.allNodes.size)
    }
}
