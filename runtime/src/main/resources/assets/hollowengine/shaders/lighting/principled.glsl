vec3 he_Principled(HeSurface s, vec3 n, vec3 pos, vec3 blockLight, vec3 sky0, vec3 sky1) {
    s.ior = max(s.ior, 1.0);
    s.roughness = clamp(s.roughness, 0.0, 1.0);
    s.metallic = clamp(s.metallic, 0.0, 1.0);
    vec3 v = normalize(-pos);
    vec3 diffuse = (1.0 - s.metallic) * s.baseColor;
    vec3 reflected = s.metallic * s.baseColor * (1.0 - 0.75 * s.roughness);
    vec3 ambient = (diffuse + reflected) * (0.32 * s.occlusion);
    vec3 sky = vec3(0.0);
    if (dot(sky0, sky0) > 0.0) sky += he_Brdf(s, n, v, normalize(sky0));
    if (dot(sky1, sky1) > 0.0) sky += he_Brdf(s, n, v, normalize(sky1));
    vec3 light = (ambient + sky * 1.85) * blockLight;
    for (int i = 0; i < he_LightCount; ++i) {
        vec3 l;
        vec3 radiance = he_LightRadiance(i, pos, l);
        if (dot(radiance, radiance) > 0.0) light += he_Brdf(s, n, v, l) * radiance * 3.14159265;
    }
    return light;
}
