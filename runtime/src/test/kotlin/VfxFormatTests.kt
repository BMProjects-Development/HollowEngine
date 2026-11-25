import net.minecraft.nbt.TagParser
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.client.vfx.VfxEnvironment
import ru.hollowhorizon.hollowengine.client.vfx.VfxExpressionLanguage
import ru.hollowhorizon.hollowengine.client.vfx.VfxInstance
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.playback.PlaybackAction
import ru.hollowhorizon.hollowengine.common.playback.PlaybackRule
import ru.hollowhorizon.hollowengine.common.playback.PlaybackSection
import ru.hollowhorizon.hollowengine.common.playback.TimelineEvent
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.migration.LegacyVfxMigration
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.*
import ru.hollowhorizon.hollowengine.common.vfx.modules.VfxForceKind
import ru.hollowhorizon.hollowengine.common.vfx.modules.VfxForceSpec
import ru.hollowhorizon.hollowengine.common.vfx.modules.VfxNoiseSpec
import ru.hollowhorizon.hollowengine.common.vfx.modules.VfxUvAnimationSpec
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Verifies canonical SNBT `.vfx` [ScenePrefab] persistence, shipped resource effects, and legacy JSON import.
 */
class VfxFormatTests {
    private val registeredHandles = ArrayList<ExtensionHandle>()

    @BeforeEach
    fun registerDescriptors() {
        val types = VfxNodeTypes.all.map { it.specClass.java } + listOf(
            VfxComponent::class.java,
            VfxCurves::class.java,
            Mesh::class.java,
            Decal::class.java,
        )
        types.forEach { type ->
            if (ComponentDescriptorRegistry.descriptorOrNull(type.kotlin) == null) {
                registeredHandles += ComponentDescriptorRegistry.registerAnnotated(type)
            }
        }
    }

    @AfterEach
    fun unregisterDescriptors() {
        registeredHandles.forEach(ExtensionHandle::close)
        registeredHandles.clear()
    }

    @Test
    fun `native scene prefab effect survives a canonical SNBT round trip`() {
        val sample = samplePrefab()
        val encoded = canonicalSnbt(sample)

        assertTrue("\"uniforms.FieldColor\"" in encoded, "A property id is not written as a plain string")
        assertFalse("hollowengine:vfx/group" in encoded, "Groups must be plain SceneObjects without VfxGroupSpec")

        val parsed = ScenePrefab.readTag(TagParser.parseTag(encoded))
        assertEquals(encoded, canonicalSnbt(parsed))

        VfxInstance.fromPrefab(parsed, "test:sample", VfxEnvironment.EMPTY).use { instance ->
            val core = assertNotNull(instance.sceneRoot.findNamed("Core"))
            assertNull(VfxBranch.settings(core))

            val beam = assertNotNull(instance.sceneRoot.findNamed("Beam"))
            val beamSpec = assertNotNull(VfxBranch.settings(beam) as? VfxBeamSpec)
            val resolvedTarget = assertNotNull(beamSpec.target?.let { beam.resolveAddress(it) })
            assertEquals("Field", resolvedTarget.name)

            val field = assertNotNull(instance.sceneRoot.findNamed("Field"))
            assertTrue(VfxBranch.curves(field).any { it.property == VfxProperty.uniform("FieldColor") })

            val sources = VfxBranch.expressions(instance.sceneRoot)
            val diagnostics = VfxExpressionLanguage.compile(sources).diagnostics
            assertTrue(diagnostics.isEmpty(), "Sample expressions failed to compile: $diagnostics")
        }
    }

    @Test
    fun `the shipped effects are canonical SNBT ScenePrefabs, compile, and resolve beams`() {
        val folder = javaClass.classLoader.getResource(EXAMPLES_PATH)?.toURI()?.let(::File)
            ?: error("The example effects are missing from the resources: $EXAMPLES_PATH")
        val files = folder.listFiles { file -> file.name.endsWith(VfxFormat.EXTENSION) }.orEmpty()
        assertEquals(
            setOf("example.vfx", "explosion.vfx", "fireworks.vfx", "lightning.vfx", "magic_shield.vfx", "sky_strike.vfx", "soul.vfx"),
            files.map { it.name }.toSet(),
        )

        files.forEach { file ->
            val bytes = file.readBytes()
            assertFalse(ScenePrefab.isBinaryNbt(bytes), "${file.name} should be stored as SNBT text")
            val text = bytes.decodeToString().removePrefix("\uFEFF").replace("\r\n", "\n")
            assertFalse(text.contains("hollowengine:vfx/group"), "${file.name} still references hollowengine:vfx/group")
            assertFalse(text.contains("\"test:"), "${file.name} contains non-canonical test descriptor ids")
            assertTrue(text.contains("hollowengine:vfx"), "${file.name} is missing canonical VfxComponent id")

            val tag = TagParser.parseTag(text)
            val prefab = ScenePrefab.readTag(tag)
            assertEquals(text.trim(), canonicalSnbt(prefab).trim(), "${file.name} is not in canonical SNBT form")

            VfxInstance.fromPrefab(prefab, "hollowengine:vfx/${file.name}", VfxEnvironment.EMPTY).use { instance ->
                assertTrue(instance.allNodes.isNotEmpty(), "${file.name} has no nodes")
                val clock = assertNotNull(VfxBranch.clock(instance.sceneRoot), "${file.name} has no VfxComponent")
                assertTrue(clock.timeline.tracks.isEmpty(), "${file.name} has unmatched legacy tracks: ${clock.timeline.tracks}")

                val sources = VfxBranch.expressions(instance.sceneRoot)
                if (sources.isNotEmpty()) {
                    val diagnostics = VfxExpressionLanguage.compile(sources).diagnostics
                    assertTrue(diagnostics.isEmpty(), "${file.name} has expressions that do not compile: $diagnostics")
                }

                instance.update(0.1f)
                if (file.name == "lightning.vfx" || file.name == "magic_shield.vfx") {
                    val beams = instance.sceneRoot.collectAll { VfxBranch.settings(it) as? VfxBeamSpec }
                    val targeted = beams.filter { (_, spec) -> spec.target != null }
                    assertTrue(targeted.isNotEmpty(), "${file.name} expected targeted beam nodes")
                    for ((node, spec) in targeted) {
                        val targetAddress = checkNotNull(spec.target)
                        assertNotNull(
                            instance.sceneRoot.resolveRelative(targetAddress.importedPath) ?: node.resolveAddress(targetAddress),
                            "${file.name} beam ${node.name} could not resolve $targetAddress",
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `legacy migration imports empty input, groups, relative beam targets, and matched curves`() {
        val empty = LegacyVfxMigration.readLegacyPrefab(ByteArray(0))
        VfxInstance.fromPrefab(empty, "test:empty", VfxEnvironment.EMPTY).use { instance ->
            assertNotNull(VfxBranch.clock(instance.sceneRoot))
            assertTrue(instance.allNodes.isEmpty())
        }

        val legacyJson = """
            {
              "nodes": [
                {
                  "type": "hollowengine:vfx/group",
                  "id": "root_group",
                  "name": "Anchor",
                  "children": [
                    {
                      "type": "hollowengine:vfx/plane",
                      "id": "target_node",
                      "name": "Target"
                    }
                  ]
                },
                {
                  "type": "hollowengine:vfx/beam",
                  "id": "arc",
                  "name": "Arc",
                  "target": "target_node"
                }
              ],
              "timeline": {
                "duration": 4.0,
                "tracks": [
                  {
                    "node": "target_node",
                    "property": "transform.position",
                    "curves": [
                      { "channel": 1, "keys": [ { "time": 0.0, "value": 2.5 } ] }
                    ]
                  },
                  {
                    "node": "missing_legacy",
                    "property": "enabled",
                    "curves": [
                      { "channel": 0, "keys": [ { "time": 0.0, "value": 1.0 } ] }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()
        val imported = LegacyVfxMigration.readLegacyPrefab(legacyJson.encodeToByteArray())
        VfxInstance.fromPrefab(imported, "test:migrated", VfxEnvironment.EMPTY).use { instance ->
            val group = assertNotNull(instance.sceneRoot.findNamed("Anchor"))
            assertNull(VfxBranch.settings(group))

            val target = assertNotNull(instance.sceneRoot.findNamed("Target"))
            assertSame(group, target.parent)
            assertEquals(2.5f, VfxBranch.curves(target).single().curves.single().keys.single().value)

            val arc = assertNotNull(instance.sceneRoot.findNamed("Arc"))
            val beam = assertNotNull(VfxBranch.settings(arc) as? VfxBeamSpec)
            assertEquals(instance.sceneRoot.selfAddressOf(target), beam.target)

            val clock = assertNotNull(VfxBranch.clock(instance.sceneRoot))
            assertEquals(1, clock.timeline.tracks.size)
            assertEquals("missing_legacy", clock.timeline.tracks.single().node)
        }
    }

    private fun samplePrefab(): ScenePrefab = Scene(SceneContext.CLIENT_DATA).use { scene ->
        val root = scene.create("effect")
        val core = root.create("Core")
        core.localTransform.translate(0f, 0.25f, 0f)

        val flame = core.create("Flame")
        val flameSpec = VfxEmitterSpec(
            emission = VfxEmission(rate = VfxValue.Const(40f), burst = 3, duration = 0f),
            shape = VfxShape(
                kind = VfxShapeKind.CONE,
                radius = VfxValue.Expr("0.1 + e.age * 0.05"),
                angle = VfxValue.Const(12f),
            ),
            spawn = VfxSpawn(
                lifetime = VfxValue.Range(0.4f, 0.9f),
                speed = VfxValue.Range(0.5f, 1.2f),
            ),
            modules = listOf(
                VfxForceSpec(id = "swirl", kind = VfxForceKind.VORTEX, strength = VfxValue.Expr("p.progress * 2")),
                VfxForceSpec(id = "wind", direction = Vec3f(1f, 0f, 0f)),
                VfxUvAnimationSpec(columns = 2, rows = 2),
            ),
        )
        val flameSettingsId = UUID.randomUUID()
        flame.attach(flameSpec, id = flameSettingsId)
        flame.attach(
            VfxCurves(
                listOf(
                    VfxNodeCurve(
                        VfxProperty.module("swirl", "strength"),
                        listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 0f), VfxKey(2f, 3f)))),
                        binding = flameSettingsId,
                    ),
                ),
            ),
            id = VfxBranch.curvesId,
        )

        val flamePlane = flame.create("Flame Plane")
        val planeSpec = VfxPlaneSpec(
            material = VfxMaterialSpec(blend = VfxBlend.ADDITIVE, uv = VfxUvRect(0f, 0f, 0.5f, 0.5f)),
            particle = VfxAppearance(
                size = VfxVec3Value(
                    VfxValue.OverTime(VfxCurve(listOf(VfxKey(0f, 0.2f), VfxKey(1f, 0f))), input = VfxCurveInput.SPEED),
                    VfxValue.ONE,
                    VfxValue.ONE,
                ),
                color = VfxColorValue.Gradient(
                    VfxGradient(
                        listOf(
                            VfxGradientStop(0f, VfxRgba(1f, 1f, 1f, 1f)),
                            VfxGradientStop(1f, VfxRgba(1f, 0.2f, 0f, 0f)),
                        ),
                    ),
                ),
            ),
        )
        flamePlane.attach(planeSpec, id = VfxBranch.settingsId)
        flamePlane.attach(Mesh(BuiltInMeshIds.PLANE), id = VfxBranch.meshId)

        val trail = flame.create("Flame Trail")
        trail.attach(VfxTrailSpec(maxPoints = 12), id = VfxBranch.settingsId)

        val field = core.create("Field")
        val fieldSettingsId = UUID.randomUUID()
        val fieldSpec = VfxSphereSpec(
            segments = 32,
            material = VfxMaterialSpec(
                shader = "hollowengine:vfx/force_field",
                uniforms = listOf(
                    VfxUniformSpec("FieldColor", VfxUniformValue.Color(VfxColorValue.Solid(VfxRgba(0.3f, 0.7f, 1f)))),
                    VfxUniformSpec("FresnelPower", VfxUniformValue.Scalar(VfxValue.Expr("2 + n.camera_distance"))),
                    VfxUniformSpec("Offset", VfxUniformValue.Vector(VfxVec3Value.all(0.5f))),
                ),
                samplers = listOf(VfxSamplerSpec("Pattern", "hollowengine:textures/particle/circle.png")),
            ),
        )
        field.attach(fieldSpec, id = fieldSettingsId)
        VfxBranch.mesh(fieldSpec)?.let { field.attach(it, id = VfxBranch.meshId) }
        field.attach(
            VfxCurves(
                listOf(
                    VfxNodeCurve(
                        VfxProperty.uniform("FieldColor"),
                        listOf(VfxTrackCurve(channel = 3, keys = listOf(VfxKey(0f, 1f), VfxKey(1f, 0f)))),
                        binding = fieldSettingsId,
                    ),
                ),
            ),
            id = VfxBranch.curvesId,
        )

        val smoke = root.create("Smoke")
        smoke.attach(
            VfxEmitterSpec(modules = listOf(VfxNoiseSpec(strength = VfxValue.Const(0.5f)))),
            id = VfxBranch.settingsId,
        )
        smoke.attach(
            VfxCurves(
                listOf(
                    VfxNodeCurve(
                        VfxProperty.ENABLED,
                        listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 0f), VfxKey(1f, 1f)))),
                    ),
                ),
            ),
            id = VfxBranch.curvesId,
        )

        val beam = root.create("Beam")
        beam.attach(VfxBeamSpec(target = root.selfAddressOf(field)), id = VfxBranch.settingsId)

        val post = root.create("Gray")
        post.attach(VfxPostEffectSpec(), id = VfxBranch.settingsId)

        root.attach(
            VfxComponent(
                timeline = VfxTimelineSpec(
                    duration = 3f,
                    events = listOf(TimelineEvent(1f, "impact")),
                    sections = listOf(
                        PlaybackSection(
                            id = "loop",
                            name = "Loop",
                            start = 0.5f,
                            end = 2.5f,
                            after = listOf(PlaybackRule("e.age > 0", PlaybackAction.REPEAT)),
                        ),
                    ),
                ),
            ),
            id = VfxBranch.clockId,
        )
        ScenePrefab.capture(root)
    }

    private fun canonicalSnbt(prefab: ScenePrefab): String =
        ByteArrayOutputStream().also(prefab::write).toByteArray().decodeToString().replace("\r\n", "\n")

    private fun SceneObject.findNamed(targetName: String): SceneObject? {
        for (child in children) {
            if (child.name == targetName) return child
            child.findNamed(targetName)?.let { return it }
        }
        return null
    }

    private fun <T : Any> SceneObject.collectAll(pick: (SceneObject) -> T?): List<Pair<SceneObject, T>> = buildList {
        fun visit(node: SceneObject) {
            pick(node)?.let { add(node to it) }
            node.children.forEach(::visit)
        }
        children.forEach(::visit)
    }

    private companion object {
        const val EXAMPLES_PATH = "assets/hollowengine/vfx"
    }
}
