package ru.hollowhorizon.hollowengine.common.scripting.source

import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.addons.project.ProjectProperties
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import java.io.File

/**
 * The local `hollowengine` directory treated as an unpacked addon project: scripts live in
 * `hollowengine/scripts` and `hollowengine/META-INF/plugin.properties` declares its namespace,
 * dependencies, and version.
 *
 * When `META-INF/plugin.properties` is absent or declares no valid id, no local project source is
 * registered until the user configures a project.
 */
class ProjectScriptSource(
    root: File = DirectoryManager.HOLLOW_ENGINE.toFile(),
    descriptor: ProjectDescriptor,
) : DirectoryScriptSource(
    namespace = descriptor.id,
    directory = root.resolve(SCRIPTS_DIRECTORY),
    classLoader = HollowEngine::class.java.classLoader,
    dependencies = descriptor.dependencies,
    fingerprint = descriptor.version,
) {
    init {
        directory.mkdirs()
    }

    data class ProjectDescriptor(val id: String, val dependencies: List<String>, val version: String)

    companion object {
        const val DESCRIPTOR_PATH = ProjectProperties.PATH
        const val SCRIPTS_DIRECTORY = "scripts"

        /** Reads the local project descriptor, or returns `null` when no project is configured. */
        fun readDescriptor(file: File): ProjectDescriptor? {
            if (!file.isFile) return null
            val properties = runCatching { ProjectProperties.read(file) }.onFailure {
                HollowEngine.LOGGER.error("Failed to read {}", file, it)
            }.getOrNull() ?: return null
            return descriptor(properties).also {
                if (it == null && properties.id.isNotBlank()) {
                    HollowEngine.LOGGER.error(
                        "Invalid namespace '{}' in {}; ignoring local project",
                        properties.id,
                        file,
                    )
                }
            }
        }

        fun descriptor(properties: ProjectProperties): ProjectDescriptor? =
            if (properties.id.matches(NAMESPACE_PATTERN) && properties.id != ScriptRegistry.ENGINE_NAMESPACE) {
                ProjectDescriptor(properties.id, properties.dependsOn, properties.version)
            } else null

        fun load(root: File = DirectoryManager.HOLLOW_ENGINE.toFile()): ProjectScriptSource? =
            readDescriptor(root.resolve(DESCRIPTOR_PATH))?.let { ProjectScriptSource(root, it) }
    }
}

internal val NAMESPACE_PATTERN = Regex("[a-z0-9_.-]+")
