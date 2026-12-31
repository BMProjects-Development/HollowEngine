float he_VolumeHistoryWeight(vec2 uv, float depth, vec2 previousUv) {
    if (he_FogDepth.y <= 0.0) return 1.0;
    vec2 shift = (previousUv - uv) * he_FogRange.zw;
    float motion = length(shift);
    if (motion < 0.01) return 1.0;
    float layer = he_VolumeLayer(uv, depth);
    if (layer <= he_FogRange.x) return 1.0;
    layer = min(layer, he_FogRange.y - 1.0);
    vec2 grid = he_FogRange.zw;
    vec2 p = uv * grid - 0.5;
    vec2 lo = max(floor(p), vec2(0.0));
    vec2 hi = min(floor(p) + 1.0, grid - 1.0);
    vec4 a = he_ColumnIntegral(lo, layer);
    vec4 b = he_ColumnIntegral(vec2(hi.x, lo.y), layer);
    vec4 c = he_ColumnIntegral(vec2(lo.x, hi.y), layer);
    vec4 d = he_ColumnIntegral(hi, layer);
    vec2 f = fract(p);
    vec4 here = mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
    vec4 du = mix(b - a, d - c, f.y);
    vec4 dv = mix(c - a, d - b, f.x);
    vec2 stepUV = shift / max(1.0, motion);
    vec4 nearby = max(here + du * stepUV.x + dv * stepUV.y, vec4(0.0));
    vec3 contrast = abs(here.rgb - nearby.rgb) / (vec3(0.05) + max(here.rgb, nearby.rgb));
    float change = max(abs(here.a - nearby.a), max(contrast.r, max(contrast.g, contrast.b)));
    return 1.0 / (1.0 + 8.0 * change);
}
