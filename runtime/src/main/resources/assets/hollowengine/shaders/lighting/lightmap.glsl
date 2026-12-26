vec4 he_LitInput(vec4 prelit, vec3 albedo, vec3 positionVS, vec3 normalVS) {
    vec3 light = he_LocalLighting(positionVS, normalVS);
    if (light == vec3(0.0)) return prelit;
    return vec4(sqrt(prelit.rgb * prelit.rgb + light * albedo * albedo), prelit.a);
}
