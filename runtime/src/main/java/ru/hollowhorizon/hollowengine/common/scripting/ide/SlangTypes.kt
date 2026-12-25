package ru.hollowhorizon.hollowengine.common.scripting.ide

/** Intrinsic spellings used for lexical highlighting and completion of incomplete documents. */
internal object SlangTypes {
    private val scalars = setOf(
        "bool", "int", "uint", "float", "half", "double", "int8_t", "uint8_t", "int16_t", "uint16_t",
        "int32_t", "uint32_t", "int64_t", "uint64_t", "float16_t", "float32_t", "float64_t",
        "min16float", "min10float", "min16int", "min12int", "min16uint",
    )
    private val dimensions = listOf("1D", "1DArray", "2D", "2DArray", "3D", "Cube", "CubeArray")
    val textures = dimensions.map { "Texture$it" }.toSet()
    val samplers = dimensions.map { "Sampler$it" }.toSet()
    val vectors = buildMap {
        for (type in scalars) for (width in 1..4) put("$type$width", type to width)
    }
    val primitiveNames = buildSet {
        add("void")
        addAll(scalars)
        addAll(vectors.keys)
        for (vector in vectors.keys) for (cols in 1..4) add("${vector}x$cols")
    }
    val names = buildSet {
        addAll(primitiveNames)
        addAll(textures)
        addAll(samplers)
        dimensions.filterNot { "Cube" in it }.forEach { add("RWTexture$it") }
        addAll(listOf(
            "vector", "matrix", "Texture2DMS", "Texture2DMSArray", "SamplerState", "SamplerComparisonState",
            "Buffer", "RWBuffer", "StructuredBuffer", "RWStructuredBuffer", "ByteAddressBuffer", "RWByteAddressBuffer",
            "AppendStructuredBuffer", "ConsumeStructuredBuffer", "ConstantBuffer", "ParameterBlock", "Ptr",
            "RaytracingAccelerationStructure", "RayQuery", "InputPatch", "OutputPatch",
        ))
    }
}
