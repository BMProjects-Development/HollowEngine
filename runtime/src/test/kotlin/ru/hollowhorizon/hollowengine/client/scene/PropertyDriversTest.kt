package ru.hollowhorizon.hollowengine.client.scene

import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.ClipPlayback
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AuthoredAnimationClip
import ru.hollowhorizon.hollowengine.common.scene.pose.SceneAnimationSample
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.client.vfx.VfxPlayback
import ru.hollowhorizon.hollowengine.client.ui.inspector.defaultDriverProperty
import ru.hollowhorizon.hollowengine.client.ui.inspector.driverMenu
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.evaluatePoses
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngine
import ru.hollowhorizon.hollowengine.common.utils.math.*
import java.io.ByteArrayOutputStream
import ru.hollowhorizon.hollowengine.common.utils.Color
import kotlin.test.*

class PropertyDriversTest {
    @Test
    fun authoredEditsToADrivenColorKeepOnlyTheChangedChannels() {
        TestComponentTypes().use { types ->
            types.register(MaterialInstance::class)
            types.register(Driver::class)
            Scene(ClientSceneContext()).use { scene ->
                val host = scene.create("host")
                val material = MaterialInstance(material = MaterialSpec(colors = mapOf("Tint" to Color.WHITE)))
                host.attach(material)
                fun bind(axis: Int, expression: String) = host.attach(Driver(
                    DriverProperty(host.componentAddressOf(material), "material.colors.Tint", axis), expression,
                ))
                val red = bind(0, "0.25")
                val green = bind(1, "0.5")
                scene.evaluatePoses()
                val current = material.material.colors.getValue("Tint")
                assertEquals(Color(0.25f, 0.5f, 1f, 1f), current)
                material.material = material.material.copy(
                    colors = mapOf("Tint" to current.copy(g = 0.75f, b = 0.1f)),
                    arguments = mapOf("Roughness" to 0.4f),
                )
                scene.evaluatePoses()
                assertEquals(Color(0.25f, 0.5f, 0.1f, 1f), material.material.colors["Tint"])
                host.detach(red)
                assertEquals(Color(1f, 0.5f, 0.1f, 1f), material.material.colors["Tint"])
                host.detach(green)
                assertEquals(Color(1f, 0.75f, 0.1f, 1f), material.material.colors["Tint"])
                assertEquals(0.4f, material.material.arguments["Roughness"])
            }
        }
    }

    @Test
    fun removingAnInputDuringAnimationReleasesItsOutputInTheSameFrame() {
        TestComponentTypes().use { types ->
            types.register(MaterialInstance::class)
            types.register(Driver::class)
            Scene(ClientSceneContext()).use { scene ->
                val host = scene.create("host")
                val source = MaterialInstance(material = MaterialSpec(arguments = mapOf("Height" to 4f)))
                val id = host.attach(source)
                val input = DriverProperty(host.componentAddressOf(source), "material.arguments.Height")
                val output = DriverProperty(host.addressOf(host), DriverTransform.POSITION, 1)
                host.attach(Driver(output, "height", listOf(DriverInput("height", input))))
                scene.evaluatePoses()
                assertEquals(4f, host.localTransform.translation.y)

                scene.evaluatePoses(extraTargets = listOf(host), beforePose = { _, _, _ -> host.detach(id) })
                assertEquals(0f, host.localTransform.translation.y)
            }
        }
    }

    @Test
    fun scaleInputDrivesFractionalEmissionOnTheSelectedChild() {
        TestComponentTypes().use { types ->
            types.register(Mesh::class)
            types.register(Driver::class)
            Scene(ClientSceneContext()).use { scene ->
                val host = scene.create("host")
                val cube = host.create("Cube")
                val id = cube.attach(Mesh(material = MaterialRef.Inline(MaterialSpec(arguments = mapOf("EmissionStrength" to 0f)))))
                val surface = assertIs<Mesh>(cube.component(id))
                val node = host.addressOf(cube)
                val output = DriverProperty(DriverTarget(node, id), "material.material.arguments.EmissionStrength")
                val input = DriverInput("scale", DriverProperty(node, DriverTransform.SCALE, 1))
                host.attach(Driver(output, "scale * 0.25", listOf(input)))
                cube.localTransform.scale(2f)
                scene.evaluatePoses()
                assertEquals(0.5f, assertIs<MaterialRef.Inline>(surface.material).material.arguments["EmissionStrength"])
                cube.localTransform.scale(0.25f)
                scene.evaluatePoses()
                assertEquals(0.125f, assertIs<MaterialRef.Inline>(surface.material).material.arguments["EmissionStrength"])
            }
        }
    }

    @Test
    fun driverNamesHaveLocalScopeAndDoNotShadowTheClock() {
        val language = driverLanguage(setOf("scale", "time"))
        val formula = ChannelFormula("time + input.time + scale + input.scale", language)
        val context = AnimatorEvaluationContext()
        context.withChannels(3f, 0f, 0f, 1f, mapOf("time" to 2f, "scale" to 1f)) {
            assertEquals(7f, formula.sample(context))
        }
        assertNotNull(ChannelFormula("input.missing", language).error)
        assertNotNull(ChannelFormula("scale", driverLanguage(emptySet())).error)
    }

    @Test
    fun transformChannelsShareDependenciesAndKeepTheAuthoredPoseAcrossReloads() {
        TestComponentTypes().use { types ->
            types.register(Driver::class)
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("host")
                val cube = root.create("Cube")
                val base = TrsTransformF().translate(2f, 3f, 4f).rotate(15f.deg, Vec3f.Z_AXIS).scale(2f)
                cube.localTransform.set(base)
                val target = root.addressOf(cube)
                val position = DriverProperty(target, DriverTransform.POSITION, 1)
                val scale = DriverProperty(target, DriverTransform.SCALE, 2)
                val spin = DriverProperty(target, DriverTransform.ROTATION, 0)
                val ids = listOf(
                    root.attach(Driver(scale, "input.height / 2", listOf(DriverInput("height", position)))),
                    root.attach(Driver(spin, "time * 90")),
                    root.attach(Driver(position, "time + 5")),
                )
                fun tick(time: Float) = scene.evaluatePoses { AnimatorEvaluationContext().apply { driverTime = time } }
                tick(1f)
                assertEquals(Vec3f(2f, 6f, 4f), cube.localTransform.translation)
                assertEquals(Vec3f(2f, 2f, 3f), cube.localTransform.scale)
                assertEquals(90f, cube.localTransform.rotation.eulerDegreesXyz().x, 0.001f)
                assertEquals(15f, cube.localTransform.rotation.eulerDegreesXyz().z, 0.001f)
                tick(0.5f)
                assertEquals(45f, cube.localTransform.rotation.eulerDegreesXyz().x, 0.001f)
                assertTrue(scene.poseEngine.restPoses().getValue(cube).hasSamePoseAs(base))
                val bytes = ByteArrayOutputStream().also(ScenePrefab.capture(root)::write).toByteArray()
                val copy = scene.create("clone")
                ScenePrefab.read(bytes.inputStream()).applyTo(copy)
                val child = assertNotNull(copy.child("Cube"))
                assertTrue(child.localTransform.hasSamePoseAs(base))
                tick(2f)
                assertEquals(7f, child.localTransform.translation.y)
                ids.forEach { root.setComponentEnabled(it, false) }
                assertTrue(cube.localTransform.hasSamePoseAs(base))
                assertEquals(7f, child.localTransform.translation.y)
            }
        }
    }

    @Test
    fun clipAndDriverCanControlDifferentAxesOfOneTransform() {
        TestComponentTypes().use { types ->
            types.register(Driver::class)
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("host")
                val cube = root.create("Cube")
                val driver = DriverProperty(root.addressOf(cube), DriverTransform.POSITION, 1)
                val id = root.attach(Driver(driver, "time * 2"))
                val clip = AuthoredAnimationClip("move", AnimationAsset(nodes = listOf(
                    NodeAnimationTrack("Cube", NodeTrackProperty.POSITION, listOf(
                        TrackCurve(0, expression = "time + 1"),
                        TrackCurve(1, expression = "4"),
                    )),
                )))
                fun sample(t: Float) = SceneAnimationSample(root, clip, t).evaluate()
                sample(0.5f)
                assertEquals(Vec3f(1.5f, 1f, 0f), cube.localTransform.translation)
                sample(0.25f)
                assertEquals(Vec3f(1.25f, 0.5f, 0f), cube.localTransform.translation)
                root.detach(id)
                assertEquals(Vec3f(1.25f, 4f, 0f), cube.localTransform.translation)
            }
        }
    }

    @Test
    fun mirroredArmReadsTheCurrentClipSampleEvenWhenSeekingBackwards() {
        TestComponentTypes().use { types ->
            types.register(Driver::class)
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("host")
                val right = root.create("Right")
                val left = root.create("Left")
                fun yaw(node: SceneObject) = DriverProperty(root.addressOf(node), DriverTransform.ROTATION, 1)
                root.attach(Driver(yaw(left), "-input.rightY", listOf(DriverInput("rightY", yaw(right)))))
                val clip = AuthoredAnimationClip("wave", AnimationAsset(nodes = listOf(
                    NodeAnimationTrack("Right", NodeTrackProperty.ROTATION, listOf(TrackCurve(1, expression = "time * 60"))),
                )))
                for (time in listOf(0.5f, 0.9f, 0.25f, 0f)) {
                    SceneAnimationSample(root, clip, time).evaluate()
                    assertEquals(time * 60, right.localTransform.rotation.eulerDegreesXyz().y, 0.001f)
                    assertEquals(-time * 60, left.localTransform.rotation.eulerDegreesXyz().y, 0.001f)
                }
            }
        }
    }

    @Test
    fun propertyMenuOpensExistingParentBindingAndTargetsTheChosenMaterialChannel() {
        TestComponentTypes().use { types ->
            types.register(Driver::class)
            types.register(MaterialInstance::class)
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("host")
                val node = root.create("Cube")
                val material = MaterialInstance(material = MaterialSpec(colors = mapOf("Tint" to Color.WHITE)))
                val id = node.attach(material)
                val path = "material.colors.Tint"
                val existing = root.attach(Driver(DriverProperty(root.componentAddressOf(material), path, 1), "time"))
                var calls = 0
                val menu = assertNotNull(driverMenu(node, id, material) { owner, selected, new ->
                    calls++
                    if (new == null) {
                        assertSame(root, owner)
                        assertEquals(existing, selected)
                    } else {
                        assertSame(node, owner)
                        assertEquals(DriverProperty(node.componentAddressOf(material), path, 2), new[Driver::output])
                    }
                })
                val property = assertNotNull(menu.property(path))
                menu.edit(property.copy(channel = 1)) { fail("Should not create a duplicate override") }
                menu.edit(property.copy(channel = 2))
                assertEquals(2, calls)
            }
        }
    }

    @Test
    fun editorTargetsTheSelectedObjectInsideAPrefab() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("Prefab")
            val child = root.create("Drive")
            val address = defaultDriverProperty(child).target.node
            assertSame(child, child.resolveOwner(address))
        }
    }

    @Test
    fun dependenciesDriveModelAndEffectWithoutAnimatorAndReleaseAuthoredValues() {
        TestComponentTypes().use { types ->
            types.register(MaterialInstance::class)
            types.register(Mesh::class)
            types.register(Driver::class)
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("host")
                val material = MaterialSpec(arguments = mapOf("Strength" to 0.1f), colors = mapOf("Tint" to Color.WHITE))
                val model = MaterialInstance(material = material)
                root.attach(model)
                val plane = assertIs<Mesh>(root.component(root.attach(Mesh(material = MaterialRef.Inline(material)))))
                val source = DriverProperty(root.componentAddressOf(model), "material.arguments.Strength")
                val output = DriverProperty(root.componentAddressOf(plane), "material.material.colors.Tint", 1)
                val binding = Driver(output, "input.strength * 0.5", listOf(DriverInput("strength", source)))
                val first = root.attach(binding)
                val strength = Driver(source, "time * 0.25")
                val id = root.attach(strength)
                fun tick(seconds: Float) = scene.evaluatePoses { AnimatorEvaluationContext().apply { time = seconds * 20f } }
                tick(2f)
                assertEquals(0.5f, model.material.arguments["Strength"])
                assertEquals(Color(1f, 0.25f, 1f, 1f), assertIs<MaterialRef.Inline>(plane.material).material.colors["Tint"])
                tick(3f)
                assertEquals(0.375f, assertIs<MaterialRef.Inline>(plane.material).material.colors["Tint"]?.g)
                strength.inputs = listOf(DriverInput("back", output))
                strength.expression = "input.back"
                tick(4f)
                assertEquals(material, model.material)
                assertEquals(MaterialRef.Inline(material), plane.material)
                strength.inputs = emptyList()
                strength.expression = "0.8"
                tick(5f)
                assertEquals(0.4f, assertIs<MaterialRef.Inline>(plane.material).material.colors["Tint"]?.g)
                root.detach(id)
                root.detach(first)
                assertEquals(MaterialRef.Inline(material), plane.material)
                assertEquals(material, model.material)
            }
        }
    }

    @Test
    fun partiallyWeightedClipDoesNotAccumulateOnOtherColorChannels() {
        TestComponentTypes().use { types ->
            types.register(MaterialInstance::class)
            types.register(Driver::class)
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("host")
                val material = MaterialInstance(material = MaterialSpec(colors = mapOf("Tint" to Color.WHITE)))
                val id = root.attach(material)
                val output = DriverProperty(root.componentAddressOf(material), "material.colors.Tint", 1)
                root.attach(Driver(output, "0.25"))
                val player = AnimationScenePlayer()
                val track = PropertyAnimationTrack(componentId = id, property = output.property,
                    curves = listOf(TrackCurve(0, expression = "0"), TrackCurve(1, expression = "0.75")))
                val asset = AnimationAsset(properties = listOf(track))
                repeat(3) {
                    scene.evaluatePoses()
                    player.apply(root, null, listOf(AnimationMoment(asset.channelView(0f, true), 0f, 0.5f)))
                    assertEquals(Color(0.5f, 0.5f, 1f, 1f), material.material.colors["Tint"])
                }
                player.clear()
                assertEquals(Color(1f, 0.25f, 1f, 1f), material.material.colors["Tint"])
            }
        }
    }

    @Test
    fun driverDoesNotPreventAnEmptyEffectFromFinishing() {
        TestComponentTypes().use { types ->
            types.register(Driver::class)
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("empty")
                root.attach(Driver())
                assertTrue(VfxPlayback(1, scene, root, null).isFinished)
            }
        }
    }

    @Test
    fun localAndElapsedTimeSurviveSerializationAndDivergeOnReverse() {
        val track = PropertyAnimationTrack(property = "material.arguments.Strength",
            curves = listOf(TrackCurve(expression = "elapsed + time + progress * weight")))
        val asset = AnimationFormat.read(AnimationFormat.write(AnimationAsset(duration = 2f, properties = listOf(track))))
        val clock = ClipPlayback()
        val local = clock.advance(2f, AnimationPlayMode.PingPong, 1f, 2.5f)
        assertEquals(1.5f, local)
        val frame = asset.channelView(local, true, elapsed = clock.elapsed, weight = 0.5f)
        assertEquals(4.375f, frame.properties.single().curves.single().keys.single().value)
        clock.reset()
        clock.advance(2f, AnimationPlayMode.Loop, 1f, 2.25f)
        assertEquals(2.25f, clock.elapsed)
        assertEquals(0.25f, clock.time)
    }
}
