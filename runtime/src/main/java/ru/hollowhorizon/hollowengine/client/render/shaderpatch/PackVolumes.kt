package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import io.github.douira.glsl_transformer.ast.node.expression.Expression
import io.github.douira.glsl_transformer.ast.node.expression.LiteralExpression
import io.github.douira.glsl_transformer.ast.node.expression.ReferenceExpression
import io.github.douira.glsl_transformer.ast.node.expression.binary.ArrayAccessExpression
import io.github.douira.glsl_transformer.ast.node.expression.binary.AssignmentExpression
import io.github.douira.glsl_transformer.ast.node.expression.binary.SubtractionExpression
import io.github.douira.glsl_transformer.ast.node.expression.unary.FunctionCallExpression
import io.github.douira.glsl_transformer.ast.node.expression.unary.MemberAccessExpression
import io.github.douira.glsl_transformer.ast.node.external_declaration.FunctionDefinition
import io.github.douira.glsl_transformer.ast.node.statement.terminal.ExpressionStatement
import io.github.douira.glsl_transformer.ast.node.type.qualifier.StorageQualifier
import io.github.douira.glsl_transformer.ast.print.ASTPrinter
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderStage.FRAGMENT
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.*
import ru.hollowhorizon.hollowengine.client.render.volumetric.VolumeComposite

internal const val VOLUME_COMPOSITE = "hollowengine:volume_composite"

internal object LocalVolumeDepth : ShaderResource

internal val bslVolume = shaderPatch(
    "hollowengine:bsl_volume", ShaderBackend.IRIS, provides = setOf(VOLUME_COMPOSITE),
) {
    matches(hasStage("composite", FRAGMENT))
    val stage = stage("composite", FRAGMENT)
    val main = stage.function("main", emptyList())
    matches(main.localInitializers("reflectionColor").isNotEmpty() && main.calls("GetWaterFog").isNotEmpty())
    val output = main.sceneOutput()
    require(output.referenceName == "color" && "reflectionColor" in output.visibleLocals())
    val reflection = main.localInitializers("reflectionColor").unique("reflection history")
    require(reflection.calls("pow").any { it.arguments.firstOrNull()?.isMember("color", "rgb") == true })
    val inputs = stage.volumeInputs(main, output, VolumeHost.BSL)
    declareVolume(stage, main)
    output.before("color.rgb = he_ApplyVolume(color.rgb, texCoord, z0, $inputs);")
}

internal val complementaryVolume = shaderPatch(
    "hollowengine:complementary_volume", ShaderBackend.IRIS, provides = setOf(VOLUME_COMPOSITE),
) {
    matches(hasStage("composite1", FRAGMENT))
    val stage = stage("composite1", FRAGMENT)
    val main = stage.function("main", emptyList())
    matches(main.localInitializers("volumetricEffect").isNotEmpty())
    val linear = main.assignmentValues("color").filter { it.linearConversion() }.unique("linear scene conversion")
    val output = main.sceneOutput()
    val rgba = output.expression.vectorConstructor("vec4")
    require(rgba?.parameters?.firstOrNull()?.references("color") == true)
    val remaining = linear.blockStatements.dropWhile { !it.contains(linear) }.drop(1)
    require(remaining.any { it.contains(output) })
    val inputs = stage.volumeInputs(main, linear, VolumeHost.COMPLEMENTARY)
    declareVolume(stage, main)
    linear.after("color = he_ApplyVolume(color, texCoord, z0, $inputs);")
}

internal val bslVolumeHistory = shaderPatch(
    "hollowengine:bsl_volume_history", ShaderBackend.IRIS, requires = setOf(VOLUME_COMPOSITE, bslVolume.id),
) {
    matches(hasStage("composite7", FRAGMENT))
    val stage = stage("composite7", FRAGMENT)
    val main = stage.function("main", emptyList())
    matches(main.calls("TemporalAA").isNotEmpty())
    val call = main.call("TemporalAA", 2)
    require(call.arguments.first().referenceName == "color" && call.arguments.last().isMember("prev", "r"))
    val temporal = stage.function("TemporalAA", listOf("vec3", "float"))
    val depth = temporal.localInitializers("depth").unique("opaque depth")
    stage.requireSample(depth.expression, VolumeHost.BSL, "depthtex1", "r")
    historyWeight(stage, temporal, "depth", allowFixedWeight = true)
}.optional()

internal val complementaryVolumeHistory = shaderPatch(
    "hollowengine:complementary_volume_history", ShaderBackend.IRIS, requires = setOf(VOLUME_COMPOSITE, complementaryVolume.id),
) {
    matches(hasStage("composite6", FRAGMENT))
    val stage = stage("composite6", FRAGMENT)
    val main = stage.function("main", emptyList())
    matches(main.calls("DoTAA").isNotEmpty())
    val call = main.call("DoTAA", 3)
    require(call.arguments.map { it.referenceName } == listOf("color", "temp", "z1"))
    val depth = main.assignmentValues("z1").unique("opaque depth")
    stage.requireSample(depth.expression, VolumeHost.COMPLEMENTARY, "depthtex1", "r")
    val temporal = stage.function("DoTAA", listOf("vec3", "vec3", "float"))
    require(temporal.parameterNames.last() == "z1")
    historyWeight(stage, temporal, "z1", allowFixedWeight = false)
}.optional()

private fun ShaderPatchScope.historyWeight(
    stage: GlslStage, temporal: GlslFunction, depth: String, allowFixedWeight: Boolean,
) {
    require(stage.hasDeclaration("vec2", "texCoord") && stage.hasDeclaration("sampler2D", "colortex2"))
    require(temporal.parameterNames.first() == "color" && temporal.calls("Reprojection").isNotEmpty())
    val history = temporal.localInitializers("tempColor").unique("history sample")
    require(history.references("colortex2").isNotEmpty() && history.references("prvCoord").isNotEmpty())
    val blend = temporal.calls("mix").filter { call ->
        val write = call.expression.parent as? AssignmentExpression ?: return@filter false
        val args = call.arguments
        write.direct() && write.left.references("color") && args.size == 3 &&
                args[0].referenceName == "color" && args[1].referenceName == "tempColor"
    }.unique("temporal blend")
    val locals = blend.visibleLocals()
    require("prvCoord" in locals && "tempColor" in locals)
    val weight = blend.arguments.last()
    require(weight.referenceName == "blendFactor" && "blendFactor" in locals ||
            allowFixedWeight && weight.expression.literal(0.5))
    VolumeComposite.declareHistory(this, stage)
    weight.replace("${weight.source} * he_VolumeHistoryWeight(texCoord, $depth, prvCoord.xy)")
}

private fun ShaderPatchScope.declareVolume(stage: GlslStage, main: GlslFunction) {
    VolumeComposite.declare(this, stage)
    val depths = setOf("z0", "z1")
    if (depths.any { main.assignmentValues(it).isNotEmpty() }) return
    for (definition in stage.edits.unit.children.filterIsInstance<FunctionDefinition>()) {
        val prototype = definition.functionPrototype
        for ((index, parameter) in prototype.parameters.withIndex()) {
            val output = parameter.type.typeQualifier?.parts?.any {
                it is StorageQualifier && (it.storageType == StorageQualifier.StorageType.OUT ||
                        it.storageType == StorageQualifier.StorageType.INOUT)
            } == true
            if (output && main.calls(prototype.name.name).any { it.arguments.getOrNull(index)?.referenceName in depths }) return
        }
    }
    resource(LocalVolumeDepth)
}

private enum class VolumeHost(val uv: String, val mask: String, val texture: String) {
    BSL("texCoord", "translucent", "colortex1"),
    COMPLEMENTARY("texelCoord", "translucentMult", "colortex3"),
}

private fun GlslStage.volumeInputs(main: GlslFunction, site: GlslExpression, host: VolumeHost): String {
    val locals = site.visibleLocals()
    require(hasDeclaration("vec2", "texCoord") && "color" in locals && "z0" in locals)
    fun sample(name: String, texture: String, channels: String?) {
        var source = main.localInitializers(name).unique("sample for $name").expression
        if (name == host.mask && host == VolumeHost.COMPLEMENTARY) {
            val difference = source as? SubtractionExpression ?: error("Expected inverted transmittance")
            require(difference.left.literal(1.0))
            source = difference.right
        }
        requireSample(source, host, texture, channels)
    }
    sample("color", "colortex0", if (host == VolumeHost.BSL) null else "rgb")
    sample("z0", "depthtex0", "r")
    if (host.mask !in locals || "z1" !in locals) return "z0, vec3(0.0)"
    sample("z1", "depthtex1", "r")
    sample(host.mask, host.texture, "rgb")
    return "z1, ${host.mask}"
}

private fun GlslStage.requireSample(source: Expression, host: VolumeHost, texture: String, channels: String?) {
    require(hasDeclaration("sampler2D", texture))
    val sample = if (channels == null) source else {
        val access = source as? MemberAccessExpression ?: error("Missing $texture channels")
        require(access.member.name == channels)
        access.operand
    }
    val call = sample as? FunctionCallExpression ?: error("Missing $texture sample")
    val args = call.parameters
    when (host) {
        VolumeHost.BSL -> require(call.functionName?.name in setOf("texture", "texture2D") && args.size == 2)
        VolumeHost.COMPLEMENTARY -> require(call.functionName?.name == "texelFetch" && args.size == 3 && args[2].literal(0.0))
    }
    require(args[0].references(texture) && args[1].references(host.uv))
}

private fun GlslFunction.sceneOutput(): GlslExpression =
    references("gl_FragData").mapNotNull { ref ->
        val target = ref.expression.parent as? ArrayAccessExpression ?: return@mapNotNull null
        if (target.left !== ref.expression || !target.right.literal(0.0)) return@mapNotNull null
        val write = target.parent as? AssignmentExpression ?: return@mapNotNull null
        if (write.left !== target) return@mapNotNull null
        require(write.direct())
        GlslExpression(edits, write.right)
    }.unique("write to scene color")

private fun GlslExpression.linearConversion(): Boolean {
    val write = expression.parent as? AssignmentExpression ?: return false
    if (!write.direct() || !isCall("pow", 2)) return false
    val args = (expression as FunctionCallExpression).parameters
    val exponent = args[1].vectorConstructor("vec3")?.parameters?.singleOrNull() ?: return false
    return args[0].references("color") && exponent.literal(2.2)
}

private fun AssignmentExpression.direct() =
    parent is ExpressionStatement && parent.parent?.parent is FunctionDefinition

private fun Expression.references(name: String) = this is ReferenceExpression && identifier.name == name

private fun Expression.literal(value: Double) = this is LiteralExpression &&
    (isFloatingPoint && floating == value || isInteger && integer.toDouble() == value)

private fun Expression.vectorConstructor(type: String): FunctionCallExpression? {
    val call = this as? FunctionCallExpression ?: return null
    val specifier = call.functionSpecifier ?: return null
    return call.takeIf { ASTPrinter.printCompact(specifier) == type }
}
