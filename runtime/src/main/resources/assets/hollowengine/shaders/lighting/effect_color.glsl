vec3 he_EffectLinear(vec3 rgb) {
    return mix(rgb / 12.92, pow(max((rgb + 0.055) / 1.055, vec3(0.0)), vec3(2.4)), step(vec3(0.04045), rgb));
}

vec3 he_EffectSrgb(vec3 rgb) {
    return mix(rgb * 12.92, 1.055 * pow(max(rgb, vec3(0.0)), vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), rgb));
}

vec3 he_EffectColor(vec3 base, vec3 emission, bool multiply) {
    if (GlowPass > 0.5) return emission;
    if (HdrTarget > 0.5) return multiply ? base : base + emission;
    return he_EffectSrgb(base + emission);
}
