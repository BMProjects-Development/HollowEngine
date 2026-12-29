vec3 he_PackLighting(vec3 pos, vec3 n, float roughness, vec3 f0, float strength, out vec3 specular) {
    specular = vec3(0.0);
    HeLightReceiver receiver = he_ShadowReceiver(pos, n);
    float n2 = dot(n, n);
    if (he_LightCount == 0 || !(n2 > 0.0)) return vec3(0.0);
    ivec2 span = he_LightRange(pos);
    int count = span.y + he_GlobalLights.y;
    if (he_ClusterGrid.w != 0) return he_DebugClusters(span, count, pos, receiver);
    if (count == 0) return vec3(0.0);
    n *= inversesqrt(n2);
    vec3 v = -pos * inversesqrt(max(dot(pos, pos), 1e-8));
    float nv = max(dot(n, v), 0.00001);
    roughness = clamp(roughness, 0.0, 1.0);
    f0 = clamp(f0, vec3(0.0), vec3(1.0));
    vec3 diffuse = vec3(0.0);
    for (int i = 0; i < count; ++i) {
        vec3 l;
        float falloff;
        vec3 radiance = he_LightRadiance(he_LightIndex(span, i), pos, n, receiver, l, falloff);
        if (dot(radiance, radiance) <= 0.0) continue;
        float nl = max(dot(n, l), 0.0);
        vec3 incoming = radiance * nl;
        diffuse += incoming;
        if (strength > 0.0) {
            vec3 h = v + l;
            h *= inversesqrt(max(dot(h, h), 1e-8));
            float nh = clamp(dot(n, h), 0.0, 1.0);
            specular += incoming * he_Fresnel(f0, dot(v, h)) *
                he_GGX(roughness, nh, nv, nl, 0.25 * falloff);
        }
    }
    specular *= 3.14159265 * max(0.0, strength);
    return diffuse;
}
