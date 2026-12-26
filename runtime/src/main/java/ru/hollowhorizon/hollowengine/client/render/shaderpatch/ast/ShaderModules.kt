package ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast

import org.anarres.cpp.Source
import org.anarres.cpp.VirtualFile
import org.anarres.cpp.VirtualFileSystem

/** Quoted includes resolve relative to their module first. Angle brackets start at the virtual root. */
internal class ShaderModules(private val modules: Map<String, String>) : VirtualFileSystem {
    private val active = linkedSetOf<String>()

    override fun getFile(path: String): VirtualFile = Module(modulePath(path))

    override fun getFile(dir: String, name: String): VirtualFile =
        getFile(if (name.startsWith('/')) name else "$dir/$name")

    private inner class Module(private val key: String) : VirtualFile {
        override fun isFile(): Boolean = key in modules
        override fun getPath(): String = key
        override fun getName(): String = key.substringAfterLast('/')
        override fun getParentFile(): VirtualFile? =
            if (key.isEmpty()) null else Module(key.substringBeforeLast('/', ""))
        override fun getChildFile(name: String): VirtualFile = getFile(key, name)

        override fun getSource(): Source {
            require(active.add(key)) { "Cyclic shader include: ${active.joinToString(" -> ")} -> $key" }
            return ShaderLexer(modules.getValue(key), key) { active.remove(key) }
        }

        override fun toString(): String = key
    }
}

internal fun modulePath(path: String): String {
    require(path.none { it.isISOControl() || it == '"' || it == '\\' }) { "Invalid shader module path '$path'" }
    val parts = ArrayDeque<String>()
    for (segment in path.split('/')) {
        when (segment) {
            "", "." -> Unit
            ".." -> require(parts.removeLastOrNull() != null) { "Include escapes the shader module root: $path" }
            else -> parts.addLast(segment)
        }
    }
    return parts.joinToString("/")
}
