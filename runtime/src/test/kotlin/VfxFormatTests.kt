import net.minecraft.SharedConstants
import net.minecraft.nbt.TagParser
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.PackLocationInfo
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.PathPackResources
import net.minecraft.server.packs.repository.PackSource
import net.minecraft.server.packs.resources.MultiPackResourceManager
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.manager.AnimatorAssets
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.sceneAnimatorComponent
import ru.hollowhorizon.hollowengine.client.ui.ide.SceneAssetDrop
import ru.hollowhorizon.hollowengine.client.ui.ide.asset.*
import ru.hollowhorizon.hollowengine.client.vfx.VfxAssets
import ru.hollowhorizon.hollowengine.client.vfx.VfxExpressionLanguage
import ru.hollowhorizon.hollowengine.client.vfx.registerVfxDescriptorsForTest
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.addons.project.ProjectExportOptions
import ru.hollowhorizon.hollowengine.common.addons.project.ProjectExporter
import ru.hollowhorizon.hollowengine.common.addons.project.ProjectImporter
import ru.hollowhorizon.hollowengine.common.addons.project.ProjectProperties
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.data.HOLLOW_ENGINE_FOLDER_PACK_ID
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.AnimatorComponent
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.ClipAnimationLayerSpec
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.SharedAssetsReload
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.ColorGradient
import ru.hollowhorizon.hollowengine.common.utils.ColorGradientStop
import ru.hollowhorizon.hollowengine.common.playback.TimelineEvent
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.files.JarAssetSource
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.*
import ru.hollowhorizon.hollowengine.common.vfx.modules.VfxForceKind
import ru.hollowhorizon.hollowengine.common.vfx.modules.VfxForceSpec
import ru.hollowhorizon.hollowengine.common.vfx.modules.VfxNoiseSpec
import ru.hollowhorizon.hollowengine.common.vfx.modules.VfxUvAnimationSpec
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.*
import java.util.jar.JarFile
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.*

/**
 * Verifies scene-native VFX persistence, packaged effects, and their animation bindings.
 */
class VfxFormatTests {
    private val registeredHandles = ArrayList<ExtensionHandle>()

    @BeforeEach
    fun registerDescriptors() {
        registeredHandles += registerVfxDescriptorsForTest(
            Driver::class.java,
            Mesh::class.java,
            Decal::class.java,
        )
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

        assertFalse("hollowengine:vfx/group" in encoded, "Groups must be plain SceneObjects without VfxGroupSpec")
        assertTrue(
            "hollowengine:animator" in encoded,
            "Sample effect should store animation binding via AnimatorComponent"
        )

        val parsed = ScenePrefab.readTag(TagParser.parseTag(encoded))
        assertEquals(encoded, canonicalSnbt(parsed))
        assertSampleEffect(parsed)
    }

    @Test
    fun `project export packs scenes and effects as binary under their original names`(@TempDir temp: Path) {
        SharedConstants.tryDetectVersion()
        val namespace = "vfx_export_test"
        val project = temp.resolve("project")
        val effectPath = "assets/$namespace/vfx/sample.vfx"
        val authored = project.resolve(effectPath)
        val authoredBytes = canonicalSnbt(samplePrefab()).encodeToByteArray()
        authored.parent.createDirectories()
        authored.writeBytes(authoredBytes)
        val oldReference = "$namespace:vfx/sample.vfx"
        val legacyPath = "assets/$namespace/effects/legacy.vfx"
        val legacyFolder = project.resolve("assets/$namespace/effects").createDirectories()
        legacyFolder.resolve("legacy.vfx").writeText("{base:\"$oldReference\"}")
        val prefabFolder = project.resolve("assets/$namespace/prefabs").createDirectories()
        val prefabPath = "assets/$namespace/prefabs/sample.prefab"
        val prefabText = "{base:\"$namespace:effects/legacy.vfx\"}"
        prefabFolder.resolve("sample.prefab").writeText(prefabText)
        val unrelatedPath = "assets/$namespace/vfx/unrelated.nbt"
        val unrelatedBytes = byteArrayOf(4, 5, 6)
        project.resolve(unrelatedPath).writeBytes(unrelatedBytes)

        val archive = temp.resolve("project.jar").toFile()
        ProjectExporter.writeAddon(
            ProjectExportOptions(archive, includeSources = true),
            ProjectProperties(id = namespace),
            projectRoot = project.toFile(),
        )
        assertTrue(authored.toFile().readBytes().contentEquals(authoredBytes))
        assertEquals(prefabText, project.resolve(prefabPath).toFile().readText())
        JarFile(archive).use { jar ->
            val scenePaths = setOf(effectPath, legacyPath, prefabPath)
            scenePaths.forEach { path ->
                val entry = assertNotNull(jar.getEntry(path))
                assertTrue(jar.getInputStream(entry).use { ScenePrefab.isBinaryNbt(it.readAllBytes()) }, path)
            }
            assertEquals(
                listOf(unrelatedPath),
                jar.entries().asSequence().map { it.name }.filter { it.endsWith(".nbt") }.toList()
            )
            val unrelated = assertNotNull(jar.getEntry(unrelatedPath))
            assertTrue(jar.getInputStream(unrelated).use { it.readAllBytes().contentEquals(unrelatedBytes) })

            val imported = ProjectImporter.readPackedScenes(jar)
            assertEquals(scenePaths, imported.keys)
            assertEquals(authoredBytes.decodeToString(), canonicalSnbt(imported.getValue(effectPath)))
            assertEquals(oldReference, imported.getValue(legacyPath).base)
            assertEquals("$namespace:effects/legacy.vfx", imported.getValue(prefabPath).base)
        }
        assertTrue(project.toFile().deleteRecursively())

        EngineAssets.registerSource(JarAssetSource(namespace, archive)).use {
            try {
                assertNotNull(ScenePrefabs.get(oldReference, LogicalSide.CLIENT))
                val legacyId = ResourceLocation.parse("$namespace:effects/legacy.vfx")
                assertEquals(legacyId, VfxAssets.resolveId(legacyId.toString()))
                val scenePrefab = assertNotNull(ScenePrefabs.get("$namespace:prefabs/sample.prefab", LogicalSide.CLIENT))
                assertSampleEffect(scenePrefab)
            } finally {
                ScenePrefabs.invalidateAll()
            }
        }
    }

    @Test
    fun `same effect filename accepts binary and text in either pack order`(@TempDir temp: Path) {
        val namespace = "vfx_pack_test"
        val binaryPack = temp.resolve("binary")
        val textPack = temp.resolve("text")
        val path = "assets/$namespace/vfx/nested"
        val binary = binaryPack.resolve(path).createDirectories().resolve("spark.vfx")
        val text = textPack.resolve(path).createDirectories().resolve("spark.vfx")
        val binaryPrefab = ScenePrefab.of(base = "$namespace:binary")
        val textPrefab = ScenePrefab.of(base = "$namespace:text")
        Files.newOutputStream(binary).use(binaryPrefab::writeBinary)
        Files.newOutputStream(text).use(textPrefab::write)
        val id = ResourceLocation.parse("$namespace:vfx/nested/spark.vfx")

        try {
            for ((order, expectedBase) in listOf(
                listOf(binaryPack, textPack) to textPrefab.base,
                listOf(textPack, binaryPack) to binaryPrefab.base,
            )) {
                val packs = order.map {
                    resourcePack(if (it == binaryPack) HOLLOW_ENGINE_FOLDER_PACK_ID else "text", it)
                }
                MultiPackResourceManager(PackType.CLIENT_RESOURCES, packs).use { manager ->
                    EngineAssets.onClientReload(manager)
        ScenePrefabs.invalidateAll()
                    assertEquals(setOf(id), VfxAssets.ids)
                    assertEquals(id, VfxAssets.resolveId("$namespace:nested/spark.vfx"))
                    assertEquals(expectedBase, VfxAssets.prefab(id)?.base)
                    val indexed = AssetIndex.load(manager, AssetResourceScope.CLIENT).files.single()
                    assertEquals(id, indexed.location)
                    assertEquals(AssetResourceState.UNTOUCHED, indexed.state)
                    assertEquals(
                        "assets/$namespace/vfx/nested/spark.vfx", indexed.projectPath(AssetResourceScope.CLIENT)
                    )
                    val editable = indexed.decodeScene(manager.readAsset(AssetResourceScope.CLIENT, indexed))
                    assertFalse(ScenePrefab.isBinaryNbt(editable))
                    assertEquals(expectedBase, ScenePrefab.read(editable).base)

                    ScenePrefabs.reloadEffect(id, LogicalSide.CLIENT)
                    assertEquals(expectedBase, VfxAssets.prefab(id)?.base)
                }
            }
        } finally {
            EngineAssets.clearClientResources()
            ScenePrefabs.invalidateAll()
        }
    }

    private fun resourcePack(name: String, path: Path): PathPackResources = PathPackResources(
        PackLocationInfo(name, Component.literal(name), PackSource.DEFAULT, Optional.empty()),
        path,
    )

    private fun assertSampleEffect(prefab: ScenePrefab) {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("effect")
            prefab.applyTo(root)

            val core = assertNotNull(root.findNamed("Core"))
            assertNull(VfxBranch.settings(core))

            val beam = assertNotNull(root.findNamed("Beam"))
            val beamSpec = assertNotNull(VfxBranch.settings(beam) as? VfxBeamSpec)
            val resolvedTarget = assertNotNull(beamSpec.target)
            assertEquals("Field", resolvedTarget.name)

            val animator = assertNotNull(root.components.values.filterIsInstance<AnimatorComponent>().singleOrNull())
            val layer = assertIs<ClipAnimationLayerSpec>(animator.layers.single())
            val clip = assertNotNull(AnimationAssets.of(layer.animation, client = true))
            assertEquals(3f, clip.duration)
            assertEquals(listOf(TimelineEvent(1f, "impact")), clip.events)

            val sources = root.collectExpressions()
            val diagnostics = VfxExpressionLanguage.compile(sources).diagnostics
            assertTrue(diagnostics.isEmpty(), "Sample expressions failed to compile: $diagnostics")
        }
    }

    @Test
    fun `the seven binary built-in effects load through the resource manager and resolve animation bindings`() {
        val folder = javaClass.classLoader.getResource(EXAMPLES_PATH)?.toURI()?.let(::File)
            ?: error("The example effects are missing from the resources: $EXAMPLES_PATH")
        val files = folder.listFiles { file -> file.isFile && file.name.endsWith(".vfx") }.orEmpty()
        assertEquals(
            setOf(
                "example.vfx",
                "explosion.vfx",
                "fireworks.vfx",
                "lightning.vfx",
                "magic_shield.vfx",
                "sky_strike.vfx",
                "soul.vfx"
            ),
            files.map { it.name }.toSet(),
        )

        val pack = resourcePack("hollowengine-vfx-test", folder.parentFile.parentFile.parentFile.toPath())
        try {
            MultiPackResourceManager(PackType.CLIENT_RESOURCES, listOf(pack)).use { manager ->
                EngineAssets.onClientReload(manager)
        ScenePrefabs.invalidateAll()
                assertEquals(files.map { ResourceLocation.parse("hollowengine:vfx/${it.name}") }.toSet(), VfxAssets.ids)
                val previous = SharedAssetsReload.clientResources
                try {
                    SharedAssetsReload.clientReloaded(manager)
                    AnimatorAssets.reload(manager)
                    files.forEach(::checkShippedEffect)
                } finally {
                    for (file in files) AnimatorAssets.unregister(ResourceLocation.parse("hollowengine:vfx/${file.name}.hemeta/main.animator"))
                    if (previous != null) SharedAssetsReload.clientReloaded(previous)
            else EngineAssets.clearClientResources()
                }
            }
        } finally {
            EngineAssets.clearClientResources()
        ScenePrefabs.invalidateAll()
        }
    }

    private fun checkShippedEffect(file: File) {
        assertTrue(ScenePrefab.isBinaryNbt(file.readBytes()), "${file.name} should be binary NBT")
        val assetId = ResourceLocation.parse("hollowengine:vfx/${file.name}")
        val prefab = assertNotNull(VfxAssets.prefab(assetId))
        assertEquals(assetId, VfxAssets.resolveId("hollowengine:${file.nameWithoutExtension}"))
        assertEquals(assetId, SceneAssetDrop.effectReference("$EXAMPLES_PATH/${file.name}"))
        val text = canonicalSnbt(prefab)
        assertFalse(text.contains("hollowengine:vfx/group"), "${file.name} still references hollowengine:vfx/group")
        assertFalse(text.contains("\"test:"), "${file.name} contains non-canonical test descriptor ids")
        assertFalse(text.contains("\"hollowengine:vfx\""), "${file.name} should have legacy VfxComponent migrated away")

        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("effect")
            prefab.applyTo(root)
            assertTrue(root.children.isNotEmpty(), "${file.name} has no nodes")
            val surfaces = root.collectAll { node -> node.components.values.filterIsInstance<Mesh>().firstOrNull() }
                .mapNotNull { (it.second.material as? MaterialRef.Inline)?.material }
            when (file.nameWithoutExtension) {
                "magic_shield" -> {
                    val driver = root.components.values.filterIsInstance<Driver>().single()
                    val target = assertNotNull(root.resolveOwner(driver.output.target.node))
                    val plane = assertIs<Mesh>(target.component(assertNotNull(driver.output.target.id)))
                    assertEquals(0.35f, assertIs<MaterialRef.Inline>(plane.material).material.colors["Tint"]?.a)
                    val field = surfaces.single { it.graph == "hollowengine:materials/force_field.material" }
                    assertEquals(2.5f, field.arguments["FresnelPower"])
                    assertEquals(0.7f, field.colors["FieldColor"]?.g)
                }
                "fireworks" -> assertEquals(3f, surfaces.maxOf { it.arguments["EmissionStrength"] ?: 0f })
                "example" -> assertTrue(surfaces.any { it.graph == DEFAULT_MODEL_MATERIAL })
            }

            if (file.nameWithoutExtension !in setOf("example", "fireworks")) {
                val animator = root.components.values.filterIsInstance<AnimatorComponent>().single()
                assertEquals("$assetId.hemeta/main.animator", animator.animator)
                val controller = assertNotNull(AnimatorAssets.get(ResourceLocation.parse(animator.animator)))
                val layer = assertIs<ClipAnimationLayerSpec>(controller.layers.single())
                assertEquals("$assetId#main.anim", layer.animation)
                val id = assertNotNull(AnimationAssets.locationOf(layer.animation))
                val clip = assertNotNull(AnimationAssets.of(layer.animation, client = true))
                assertTrue(clip.nodes.isNotEmpty() || clip.properties.isNotEmpty(), file.name)
                for (track in clip.nodes) assertNotNull(root.resolveRelative(assertNotNull(track.target).path))
                for (track in clip.properties) {
                    val node = assertNotNull(root.resolveRelative(assertNotNull(track.target).path))
                    val component = assertNotNull(node.component(assertNotNull(track.componentId)))
                    assertNotNull(ComponentFields.read(component, track.property), "$id: ${track.property}")
                }
                val runtime = assertNotNull(root.sceneAnimatorComponent())
                val targets = clip.nodes.map { assertNotNull(root.resolveRelative(assertNotNull(it.target).path)) }
                val initial = targets.map { TrsTransformF().set(it.localTransform) }
                val animated = (0..(clip.duration * 20).toInt()).any { frame ->
                    runtime.advance(AnimatorEvaluationContext().apply {
                        gameTime = frame / 20f
                        time = gameTime * 20f
                    }, frame.toLong())
                    targets.indices.any { !targets[it].localTransform.hasSamePoseAs(initial[it]) }
                }
                assertTrue(animated, "$id did not move any of its targets")
            }

            val sources = root.collectExpressions()
            if (sources.isNotEmpty()) {
                val diagnostics = VfxExpressionLanguage.compile(sources).diagnostics
                assertTrue(diagnostics.isEmpty(), "${file.name} has expressions that do not compile: $diagnostics")
            }

            scene.vfxEffects?.update(0.1f)
            if (file.nameWithoutExtension in setOf("lightning", "magic_shield")) {
                val beams = root.collectAll { VfxBranch.settings(it) as? VfxBeamSpec }
                val targeted = beams.filter { (_, spec) -> spec.targetAddress != null }
                assertTrue(targeted.isNotEmpty(), "${file.name} expected targeted beam nodes")
                for ((node, spec) in targeted) {
                    val targetAddress = checkNotNull(spec.targetAddress)
                    assertNotNull(
                        root.resolveRelative(targetAddress.path) ?: node.resolveAddress(targetAddress),
                        "${file.name} beam ${node.name} could not resolve $targetAddress",
                    )
                }
            }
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
                VfxForceSpec(kind = VfxForceKind.VORTEX, strength = VfxValue.Expr("p.progress * 2")),
                VfxForceSpec(direction = Vec3f(1f, 0f, 0f)),
                VfxUvAnimationSpec(columns = 2, rows = 2),
            ),
        )
        val flameSettingsId = UUID.randomUUID()
        flame.attach(flameSpec, id = flameSettingsId)

        val flamePlane = flame.create("Flame Plane")
        val planeSpec = ParticleAppearance(
            uv = VfxUvRect(0f, 0f, 0.5f, 0.5f),
            particle = VfxAppearance(
                size = VfxVec3Value(
                    VfxValue.OverTime(
                        AnimCurve(listOf(CurveKey(0f, 0.2f), CurveKey(1f, 0f))),
                        input = VfxCurveInput.SPEED
                    ),
                    VfxValue.ONE,
                    VfxValue.ONE,
                ),
                color = VfxColorValue.Gradient(
                    ColorGradient(
                        listOf(
                            ColorGradientStop(0f, Color(1f, 1f, 1f, 1f)),
                            ColorGradientStop(1f, Color(1f, 0.2f, 0f, 0f)),
                        ),
                    ),
                ),
            ),
        )
        flamePlane.attach(planeSpec, id = VfxBranch.settingsId)
        flamePlane.attach(Mesh(BuiltInMeshIds.PLANE, material = MaterialRef.Inline(
            particleMaterial(blend = MaterialBlend.ADDITIVE))), id = VfxBranch.meshId)

        val trail = flame.create("Flame Trail")
        trail.attach(VfxTrailSpec(maxPoints = 12), id = VfxBranch.settingsId)

        val field = core.create("Field")
        val fieldSettingsId = UUID.randomUUID()
        val fieldSpec = Mesh(BuiltInMeshIds.SPHERE, segments = 32, material = MaterialRef.Inline(
            MaterialSpec(
                graph = "hollowengine:materials/force_field.material",
                colors = mapOf("FieldColor" to Color(0.3f, 0.7f, 1f)),
                arguments = mapOf("FresnelPower" to 2f),
                vectors = mapOf("Offset" to List(3) { 0.5f }),
                textures = mapOf("Pattern" to TextureSource.Asset("hollowengine:textures/particle/circle.png")),
            ),
        ))
        field.attach(fieldSpec, id = fieldSettingsId)

        val smoke = root.create("Smoke")
        smoke.attach(
            VfxEmitterSpec(modules = listOf(VfxNoiseSpec(strength = VfxValue.Const(0.5f)))),
            id = VfxBranch.settingsId,
        )

        val beam = root.create("Beam")
        beam.attach(VfxBeamSpec(target = root.selfAddressOf(field)), id = VfxBranch.settingsId)

        val post = root.create("Gray")
        post.attach(VfxPostEffectSpec(), id = VfxBranch.settingsId)

        val sampleAnimId = "test:sample_effect.anim"
        AnimationAssets.put(
            sampleAnimId,
            AnimationAsset(
                duration = 3f,
                properties = listOf(
                    PropertyAnimationTrack(
                        target = SceneAddress.self("Core", "Field"),
                        componentId = fieldSettingsId,
                        property = "material.material.colors.FieldColor",
                        curves = listOf(TrackCurve(channel = 3, keys = listOf(CurveKey(0f, 1f), CurveKey(1f, 0f)))),
                    ),
                ),
                events = listOf(TimelineEvent(1f, "impact")),
            ),
        )
        root.attach(
            AnimatorComponent(
                layers = listOf(ClipAnimationLayerSpec(id = "main", animation = sampleAnimId)),
            ),
        )
        ScenePrefab.capture(root)
    }

    private fun SceneObject.collectExpressions(): List<String> = buildList {
        fun visit(node: SceneObject) {
            node.components.values.filterIsInstance<VfxNodeSpec>().forEach { addAll(it.expressions()) }
            node.children.forEach(::visit)
        }
        visit(this@collectExpressions)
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
