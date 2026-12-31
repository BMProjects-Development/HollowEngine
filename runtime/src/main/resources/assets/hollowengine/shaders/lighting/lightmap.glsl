vec4 he_LitInput(vec4 prelit, vec3 albedo, vec3 positionVS, vec3 normalVS, HeDecals decal) {
    vec3 light;
    vec3 added = decal.emission;
    if (decal.surface.z + decal.surface.w > 0.0) {
        vec2 surface = he_DecalSurface(decal, vec2(1.0, 0.0));
        vec3 f0 = mix(vec3(0.04), he_ProjectionLinear(albedo), surface.y);
        vec3 specular;
        light = he_PackLighting(positionVS, normalVS, surface.x, f0, 1.0, specular) * (1.0 - surface.y);
        added += specular * (1.0 - decal.unlit);
    } else {
        light = he_LocalLighting(positionVS, normalVS);
    }
    if (light == vec3(0.0) && added == vec3(0.0)) return prelit;
    return vec4(sqrt(prelit.rgb * prelit.rgb + light * albedo * albedo + added), prelit.a);
}
