vec4 he_GridTexel(vec2 cell, float plane) {
#if __VERSION__ >= 130
    return texelFetch(he_FogGrid, ivec3(cell, plane), 0);
#else
    vec2 uv = (cell + 0.5) / he_FogRange.zw;
    return texture3D(he_FogGrid, vec3(uv, (plane + 0.5) * he_FogDepth.z));
#endif
}

vec4 he_EndValue(vec2 uv) {
    vec3 address = vec3(uv, (he_FogRange.y - 0.5) * he_FogDepth.z);
#if __VERSION__ >= 130
    return textureLod(he_FogGrid, address, 0.0);
#else
    return texture3D(he_FogGrid, address);
#endif
}

float he_ColumnIndex(vec2 knot, float layer) {
    float t = layer - knot.x;
    if (t <= 0.0) return layer;
    if (t >= 1.0) return layer + 1.0;
    if (t <= knot.y) return knot.x + t / max(knot.y, 1e-6);
    return knot.x + 1.0 + (t - knot.y) / max(1.0 - knot.y, 1e-6);
}

vec4 he_ColumnIntegral(vec2 center, float layer) {
    vec2 knot = he_GridTexel(center, floor(1.0 / he_FogDepth.z - 0.5)).rg;
    float index = he_ColumnIndex(knot, layer);
    float base = floor(index);
    vec4 a = base <= he_FogRange.x ? vec4(0.0, 0.0, 0.0, 1.0) : he_GridTexel(center, base - 1.0);
    vec4 b = he_GridTexel(center, min(base, he_FogRange.y - 1.0));
    float q = clamp(b.a / max(a.a, 1e-6), 0.0, 1.0);
    float f = fract(index);
    float w = q > 0.999 ? f : (1.0 - pow(max(q, 1e-7), f)) / (1.0 - q);
    return mix(a, b, w);
}

vec4 he_LastIntegral(vec2 pixel, vec2 left, vec2 right) {
    vec2 lo = (pixel + 0.5 - left / (1.0 - right)) / he_FogRange.zw;
    vec2 hi = (pixel + 1.5) / he_FogRange.zw;
    vec4 a = mix(he_EndValue(lo), he_EndValue(vec2(hi.x, lo.y)), right.x);
    vec4 b = mix(he_EndValue(vec2(lo.x, hi.y)), he_EndValue(hi), right.x);
    return mix(a, b, right.y);
}

vec4 he_VolumeIntegral(vec2 uv, float layer) {
    if (layer <= he_FogRange.x) return vec4(0.0, 0.0, 0.0, 1.0);
    vec2 size = he_FogRange.zw;
    vec2 p = uv * size;
    vec2 f = fract(p);
    vec2 left = 0.5 * (1.0 - f) * (1.0 - f);
    vec2 right = 0.5 * f * f;
    if (layer >= he_FogRange.y - 1.0) return he_LastIntegral(floor(p), left, right);
    vec2 mid = 1.0 - left - right;
    vec4 sum = vec4(0.0);
    for (int j = -1; j <= 1; ++j) {
        float wy = j < 0 ? left.y : (j > 0 ? right.y : mid.y);
        for (int i = -1; i <= 1; ++i) {
            float wx = i < 0 ? left.x : (i > 0 ? right.x : mid.x);
            vec2 center = clamp(floor(p) + vec2(i, j), vec2(0.0), size - 1.0);
            sum += wx * wy * he_ColumnIntegral(center, layer);
        }
    }
    return sum;
}
