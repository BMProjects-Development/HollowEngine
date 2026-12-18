package ru.hollowhorizon.hollowengine.common.vfx

import ru.hollowhorizon.hollowengine.common.animation.AnimationValueTypes
import ru.hollowhorizon.hollowengine.common.animation.NumericType
import ru.hollowhorizon.hollowengine.common.models.ComponentFields.Kind
import ru.hollowhorizon.hollowengine.common.utils.Color

internal fun AnimationValueTypes.registerVfxAnimationTypes() {
    val scalar = NumericType("hollowengine:vfx/scalar", VfxValue::class, Kind.NUMBER,
        { floatArrayOf(it.constantOr(0f)) }, { _, v, _ -> VfxValue.of(v[0]) })
    val vector = NumericType("hollowengine:vfx/vector", VfxVec3Value::class, Kind.VECTOR,
        { it.constants() }, { old, v, mask ->
            VfxVec3Value(v.channel(0, mask, old.x), v.channel(1, mask, old.y), v.channel(2, mask, old.z))
        })
    val color = NumericType("hollowengine:vfx/color", VfxColorValue::class, Kind.COLOR,
        { it.constants() }, { old, v, mask ->
            if (old is VfxColorValue.Channels) VfxColorValue.Channels(
                v.channel(0, mask, old.r), v.channel(1, mask, old.g), v.channel(2, mask, old.b), v.channel(3, mask, old.a),
            ) else VfxColorValue.Solid(Color(v[0], v[1], v[2], v[3]))
        })
    register(scalar)
    register(vector)
    register(color)
    register(scalar.wrapped("hollowengine:vfx/uniform_scalar", VfxUniformValue.Scalar::class, { it.value }, VfxUniformValue::Scalar))
    register(vector.wrapped("hollowengine:vfx/uniform_vector", VfxUniformValue.Vector::class, { it.value }, VfxUniformValue::Vector))
    register(color.wrapped("hollowengine:vfx/uniform_color", VfxUniformValue.Color::class, { it.value }, VfxUniformValue::Color))
}

private fun FloatArray.channel(index: Int, mask: Int, original: VfxValue) =
    if (mask and (1 shl index) == 0) original else VfxValue.of(this[index])
