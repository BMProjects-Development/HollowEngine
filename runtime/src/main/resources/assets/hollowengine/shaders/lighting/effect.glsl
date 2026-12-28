vec3 he_EffectLight(HeSurface s, vec3 position, vec3 geometry, vec3 view, vec2 uv) {
    if (WorldLit < 0.5) return s.baseColor;
    vec3 n = he_MappedNormal(position, uv, geometry, s.normal);
    vec3 positionVS = (ModelViewMat * vec4(position, 1.0)).xyz;
    vec3 normalVS = mat3(ModelViewMat) * n;
    vec3 viewVS = mat3(ModelViewMat) * view;
    vec3 f = he_EnvironmentFresnel(s, max(dot(n, view), 0.0));
    vec3 diffuse = (1.0 - f) * (1.0 - s.metallic) * s.baseColor;
    vec3 indirect = (diffuse + f) * s.occlusion * he_EffectLinear(effectLight);
    return indirect + he_LocalBrdf(s, normalVS, viewVS, positionVS);
}
