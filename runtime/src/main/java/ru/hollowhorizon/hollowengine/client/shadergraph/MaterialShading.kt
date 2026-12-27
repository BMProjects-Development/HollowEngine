package ru.hollowhorizon.hollowengine.client.shadergraph

/** The graph preview and model renderer share the same BRDF. */
internal object MaterialShading {
    private fun read(module: String) = checkNotNull(javaClass.getResourceAsStream("/assets/hollowengine/shaders/lighting/$module.glsl"))
        .bufferedReader().use { it.readText() }

    val surface by lazy { read("surface") }
    val brdf by lazy { read("bsdf") }
    val preview by lazy { surface + "\n" + brdf + "\n" + read("preview") }

    private val layout = listOf(
        "BaseColor", "Alpha", "AlphaCutoff", "Emission", "Roughness", "Metallic",
        "Occlusion", "Normal", "IOR", "Coat", "CoatRoughness",
    ).map { name ->
        val field = ShaderInterfaceNodes.principledFields.single { it.name == name }
        surfaceOutputKey(name) to shaderLiteral(field.type, field.default)
    }

    fun construct(value: (name: String, fallback: String) -> String): String =
        layout.joinToString(prefix = "HeSurface(", postfix = ")") { (key, fallback) -> value(key, fallback) }
}
