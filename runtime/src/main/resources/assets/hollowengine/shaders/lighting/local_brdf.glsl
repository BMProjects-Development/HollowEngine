vec3 he_LocalBrdf(HeSurface s, vec3 n, vec3 v, vec3 pos) {
    HeLightReceiver receiver = he_ShadowReceiver(pos, n);
    float n2 = dot(n, n), v2 = dot(v, v);
    if (he_LightCount == 0 || !(n2 > 0.0 && v2 > 0.0)) return vec3(0.0);
    ivec2 span = he_LightRange(pos);
    int count = span.y + he_GlobalLights.y;
    if (he_ClusterGrid.w != 0) return he_DebugClusters(span, count, pos, receiver);
    if (count == 0) return vec3(0.0);
    n *= inversesqrt(n2);
    v *= inversesqrt(v2);
    s.ior = max(s.ior, 1.0);
    s.roughness = clamp(s.roughness, 0.0, 1.0);
    s.metallic = clamp(s.metallic, 0.0, 1.0);
    s.coat = clamp(s.coat, 0.0, 1.0);
    s.coatRoughness = clamp(s.coatRoughness, 0.0, 1.0);
    vec3 light = vec3(0.0);
    for (int i = 0; i < count; ++i) {
        vec3 l;
        float falloff;
        vec3 radiance = he_LightRadiance(he_LightIndex(span, i), pos, n, receiver, l, falloff);
        if (dot(radiance, radiance) <= 0.0) continue;
        light += he_Brdf(s, n, v, l, 0.25 * falloff) * radiance * 3.14159265;
    }
    return light;
}
