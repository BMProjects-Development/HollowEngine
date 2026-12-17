package ru.hollowhorizon.hollowengine.client.ui.style

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.ui.HollowUiResourceAccess
import ru.hollowhorizon.hollowengine.client.ui.StyleImportModifier
import ru.hollowhorizon.hollowengine.client.ui.UiNode
import ru.hollowhorizon.hollowengine.client.ui.flattenModifiers
import java.util.*
import java.util.concurrent.ConcurrentHashMap

fun interface HssResourceLoader {
    fun load(location: String): CompiledHss

    fun version(location: String): Long = 0L
}

sealed interface UiStylesheetReference {
    fun resolve(): CompiledHss

    fun revision(): Long

    data class Compiled(private val stylesheet: CompiledHss) : UiStylesheetReference {
        override fun resolve(): CompiledHss = stylesheet

        override fun revision(): Long = 0L
    }

    data class Resource(
        private val location: String,
        private val loader: HssResourceLoader,
    ) : UiStylesheetReference {
        private var cachedVersion: Long? = null
        private var cachedStylesheet: CompiledHss? = null

        @Synchronized
        override fun resolve(): CompiledHss {
            val version = revision()
            val stylesheet = cachedStylesheet
            if (stylesheet != null && cachedVersion == version) return stylesheet
            val loaded = try {
                loader.load(location)
            } catch (error: Exception) {
                HollowEngine.LOGGER.warn("Could not reload HSS '{}'; keeping the last working stylesheet", location, error)
                stylesheet ?: CompiledHss(emptyList())
            }
            cachedVersion = version
            cachedStylesheet = loaded
            return loaded
        }

        override fun revision(): Long = loader.version(location)
    }
}

object MinecraftHssResourceLoader : HssResourceLoader {
    private val locations = ConcurrentHashMap<String, ResourceLocation>()
    private val stylesheets = ConcurrentHashMap<String, UiStylesheetReference.Resource>()

    /** What each stylesheet imported when it was last compiled, so editing an import reloads it too. */
    private val imports = ConcurrentHashMap<String, List<String>>()

    private val source = object : HssResourceLoader {
        override fun load(location: String): CompiledHss {
            val document = parseHss(HollowUiResourceAccess.readText(resourceLocation(location)))
            val scope = HssScope.of(document)
            imports[location] = scope.imported
            return compileHss(document, scope = scope)
        }

        override fun version(location: String): Long = MinecraftHssResourceLoader.version(location)
    }

    override fun load(location: String): CompiledHss {
        return stylesheets.computeIfAbsent(location) { UiStylesheetReference.Resource(it, source) }.resolve()
    }

    override fun version(location: String): Long {
        var version = HollowUiResourceAccess.version(resourceLocation(location)) * 31L + HssFilterAlias.point.generation
        imports[location]?.forEach { imported ->
            version = version * 31L + HollowUiResourceAccess.version(resourceLocation(imported))
        }
        return version
    }

    private fun resourceLocation(location: String): ResourceLocation =
        locations.computeIfAbsent(location, ResourceLocation::parse)
}

fun UiNode.stylesheetRevision(): Long {
    var revision = 1L
    val stack = ArrayDeque<UiNode>()
    stack.add(this)
    while (stack.isNotEmpty()) {
        val node = stack.removeLast()
        for (modifier in node.modifiers.flattenModifiers()) {
            if (modifier is StyleImportModifier) {
                revision = revision * 31L + modifier.reference.revision()
            }
        }
        node.children.forEach(stack::add)
    }
    return revision
}
