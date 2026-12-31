float he_VanillaLobe(vec3 n, vec3 v, vec3 l, float smoothness) {
    float nl = max(dot(n, l), 0.0);
    vec3 h = l + v;
    float nh = clamp(dot(n, h) * inversesqrt(max(dot(h, h), 1e-8)), 0.0, 1.0);
    return nl * smoothness * pow(nh, mix(6.0, 80.0, smoothness));
}

vec3 he_Principled(HeSurface s, vec3 n, vec3 pos, vec3 mapColor, vec3 key, vec3 fill, vec2 levels, HeReflection screen) {
    s.ior = max(s.ior, 1.0);
    s.roughness = clamp(s.roughness, 0.0, 1.0);
    s.metallic = clamp(s.metallic, 0.0, 1.0);
    s.coat = clamp(s.coat, 0.0, 1.0);
    s.coatRoughness = clamp(s.coatRoughness, 0.0, 1.0);
    vec3 v = he_ViewDirection(pos);
    float nv = max(dot(n, v), 0.0);
    float coat = s.coat * he_Fresnel(vec3(0.04), nv).r;
    float level = max(levels.x, levels.y);
    mat3 environment = he_ViewToWorld;
    if (he_Studio && ProjMat[1][1] < 0.0) environment[1] = -environment[1];
    vec3 fresnel = he_EnvironmentFresnel(s, nv);
    vec3 lightmap = he_Linear(mapColor);
    vec3 light;
    if (he_Studio) {
        light = he_StudioDiffuse(s, normalize(environment * n), fresnel) * (1.0 - coat);
    } else {
        key *= inversesqrt(max(dot(key, key), 1e-8));
        fill *= inversesqrt(max(dot(fill, fill), 1e-8));
        float diffuse = min(1.0, 0.4 + 0.6 * (max(dot(n, key), 0.0) + max(dot(n, fill), 0.0)));
        fresnel *= mix(1.0 - s.roughness * s.roughness, 1.0, s.metallic);
        vec3 base = he_Linear(he_Srgb(s.baseColor) * mapColor * diffuse);
        light = base * (1.0 - s.metallic) * s.occlusion * (1.0 - coat) * (1.0 - fresnel);
        float gloss = 1.0 - mix(s.roughness, s.coatRoughness, coat);
        if (gloss > 0.0 && level > 0.0) {
            float highlight = he_VanillaLobe(n, v, key, gloss) + he_VanillaLobe(n, v, fill, gloss);
            light += mix(fresnel, vec3(1.0), coat) * (0.5 * highlight * level) * lightmap;
        }
    }
    bool baseReflects = any(notEqual(fresnel, vec3(0.0)));
    bool illuminated = he_Studio || level > 0.0 || screen.base.a > 0.0 || screen.coat.a > 0.0;
    if (illuminated && s.occlusion != 0.0 && (baseReflects || coat > 0.0)) {
        vec3 reflected = normalize(environment * reflect(-v, n));
        vec3 reflection = vec3(0.0);
        if (baseReflects) {
            vec3 fallback = he_Environment(reflected, s.roughness, lightmap, levels);
            reflection = fresnel * mix(fallback, screen.base.rgb, screen.base.a);
        }
        if (coat > 0.0) {
            vec3 cover = he_Environment(reflected, s.coatRoughness, lightmap, levels);
            reflection = mix(reflection, mix(cover, screen.coat.rgb, screen.coat.a), coat);
        }
        light += reflection * s.occlusion;
    }
    light += he_LocalBrdf(s, n, v, pos);
    return he_Studio ? he_StudioHighlights(light) : light;
}
