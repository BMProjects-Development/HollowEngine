vec4 sg_principled(HeSurface s, vec3 geometry, vec3 position, vec3 v, vec2 uv) {
    vec3 n = he_MappedNormal(position, uv, geometry, s.normal);
    float nv = max(dot(n, v), 0.0);
    vec3 r = reflect(-v, n);
    float coat = s.coat * he_Fresnel(vec3(0.04), nv).r;
    vec3 fresnel = he_EnvironmentFresnel(s, nv);
    vec3 reflection = fresnel * he_StudioEnvironment(r, s.roughness);
    if (coat > 0.0) reflection = mix(reflection, he_StudioEnvironment(r, s.coatRoughness), coat);
    vec3 light = he_StudioDiffuse(s, n, fresnel) * (1.0 - coat) + reflection * s.occlusion;
    vec3 rgb = he_StudioHighlights(light) + s.emission;
    return sg_surface(pow(max(rgb, vec3(0.0)), vec3(1.0 / 2.2)), s.alpha, vec3(0.0), s.cutoff);
}
