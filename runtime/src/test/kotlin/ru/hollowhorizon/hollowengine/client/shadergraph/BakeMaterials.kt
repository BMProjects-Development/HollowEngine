package ru.hollowhorizon.hollowengine.client.shadergraph

import java.io.File

/** Build-time entry point. Uses the same stage generator and resource keys as project export. */
fun main(args: Array<String>) {
    val output = File(args[1])
    val verify = args.getOrNull(2) == "verify"
    if (verify) {
        check(SlangBackend::class.java.getResource("/META-INF/services/${SlangBackend::class.java.name}") == null) {
            "The player verification classpath contains a Slang compiler provider"
        }
    }
    val written = mutableSetOf<File>()
    val root = File(args[0])
    val files = root.walkTopDown().filter(File::isFile).map { "assets/" + it.relativeTo(root).invariantSeparatorsPath to it }
    for ((path, source) in ShaderMaterials.bakeAssets(files)) {
        val target = output.resolve(path)
        if (verify) {
            check(target.readText() == source) { "Unexpected stage $path" }
            continue
        }
        target.parentFile.mkdirs()
        target.writeText(source)
        written += target
    }
    if (verify) return
    output.walkTopDown().filter { it.isFile && it !in written && it.name.endsWith(".glsl") }.forEach { it.delete() }
}
