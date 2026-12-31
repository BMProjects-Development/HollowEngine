vec4 he_VolumeAt(vec2 uv, float depth) {
    return he_VolumeIntegral(uv, he_VolumeLayer(uv, depth));
}

vec3 he_ApplyVolume(vec3 color, vec2 uv, float z0, float z1, vec3 transmission) {
    if (he_FogDepth.y <= 0.0) return color;
    vec4 front = he_VolumeAt(uv, z0);
    vec3 result = color * front.a + front.rgb;
    if (z1 > z0 && any(greaterThan(transmission, vec3(0.0)))) {
        vec4 back = he_VolumeAt(uv, z1);
        result = mix(result, color * back.a + back.rgb, clamp(transmission, 0.0, 1.0));
    }
    return result;
}
