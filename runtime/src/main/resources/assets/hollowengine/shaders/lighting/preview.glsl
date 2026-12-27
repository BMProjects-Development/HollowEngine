vec4 sg_principled(HeSurface s, vec3 geometry, vec3 position, vec3 v, vec2 uv) {
    vec3 n = he_MappedNormal(position, uv, geometry, s.normal);
    vec3 key = he_Brdf(s, n, v, normalize(vec3(0.65, 0.8, 0.65)));
    vec3 fill = he_Brdf(s, n, v, normalize(vec3(-0.9, 0.15, 0.4)));
    vec3 rgb = key * 2.4 + fill * 0.8 + s.baseColor * s.occlusion * 0.16 + s.emission;
    return sg_surface(pow(max(rgb, vec3(0.0)), vec3(1.0 / 2.2)), s.alpha, vec3(0.0), s.cutoff);
}
