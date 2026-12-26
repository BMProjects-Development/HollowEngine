vec4 he_LitInput(vec4 original, vec3 tint, vec3 positionVS, vec3 normalVS) {
    vec3 light = he_LocalLighting(positionVS, normalVS);
    if (light == vec3(0.0)) return original;
    return vec4(sqrt(original.rgb * original.rgb + light * tint * tint), original.a);
}
