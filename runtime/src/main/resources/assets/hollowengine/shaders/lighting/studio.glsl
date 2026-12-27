vec3 he_StudioEnvironment(vec3 r, float roughness) {
    vec3 floorLight = vec3(0.30, 0.275, 0.25);
    vec3 ceiling = vec3(0.65, 0.72, 0.84);
    vec3 room = mix(floorLight, ceiling, smoothstep(-0.2, 0.65, r.y));
    float blur = roughness * roughness;
    float horizon = smoothstep(0.0, 0.24 + blur, abs(r.y + 0.12));
    room *= mix(0.42 + 0.46 * blur, 1.0, horizon);
    float width = 0.06 + blur * 0.45;
    float key = dot(r, normalize(vec3(0.65, 0.8, 0.65)));
    float rim = dot(r, normalize(vec3(-0.9, 0.15, 0.4)));
    float panels = 2.0 * smoothstep(0.91 - width, 0.91 + width, key)
                 + 1.3 * smoothstep(0.96 - width, 0.96 + width, rim);
    return room + vec3(panels * (1.0 - blur));
}

vec3 he_StudioDiffuse(HeSurface s, vec3 n, vec3 fresnel) {
    float key = max(dot(n, normalize(vec3(0.65, 0.8, 0.65))), 0.0);
    float fill = max(dot(n, normalize(vec3(-0.9, 0.15, 0.4))), 0.0);
    vec3 diffuse = s.baseColor * (1.0 - s.metallic) * (1.0 - fresnel);
    return diffuse * (0.18 * s.occlusion + 0.65 * key + 0.22 * fill);
}

vec3 he_StudioHighlights(vec3 light) {
    const float knee = 0.8;
    const float headroom = 1.0 - knee;
    float peak = max(max(light.r, light.g), light.b);
    if (peak <= knee) return light;
    float excess = peak - knee;
    float mapped = knee + headroom * excess / (headroom + excess);
    return light * (mapped / peak);
}
