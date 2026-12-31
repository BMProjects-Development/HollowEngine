float he_VolumeLayer(vec2 uv, float depth) {
    vec4 p = he_FogUnproject * vec4(uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
    float coord;
    if (he_FogDepth.w > 0.0) {
        vec3 eye = he_FogUnproject[2].xyz / he_FogUnproject[2].w;
        coord = log(1.0 + length(p.xyz - eye * p.w) / (max(p.w, 1e-8) * he_FogDepth.w));
    } else {
        coord = -p.z / p.w;
    }
    float layer = (coord - he_FogDepth.x) / he_FogDepth.y;
    if (he_FogDepth.w <= 0.0) return layer;
    float h = he_FogDepth.y;
    return floor(layer) + (exp(fract(layer) * h) - 1.0) / (exp(h) - 1.0);
}
