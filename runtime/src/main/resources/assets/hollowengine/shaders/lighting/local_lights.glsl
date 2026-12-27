vec3 he_LightRadiance(int i, vec3 positionVS, out vec3 toLight, out float falloff) {
    vec4 source = he_LightPositionRadius[i];
    vec3 offsetVS = source.xyz - positionVS;
    float distanceSquared = dot(offsetVS, offsetVS);
    float radiusSquared = source.w * source.w;
    toLight = vec3(0.0);
    falloff = 0.0;
    if (distanceSquared >= radiusSquared || distanceSquared == 0.0) return vec3(0.0);
    toLight = offsetVS * inversesqrt(distanceSquared);
    vec4 axisInner = he_LightDirectionInner[i];
    vec4 colorOuter = he_LightColorOuter[i];
    float weight = 1.0 - distanceSquared / radiusSquared;
    falloff = 1.0 / (1.0 + distanceSquared);
    weight *= weight * falloff;
    if (dot(axisInner.xyz, axisInner.xyz) > 0.0) {
        float angleCos = dot(-toLight, axisInner.xyz);
        weight *= axisInner.w > colorOuter.w
            ? smoothstep(colorOuter.w, axisInner.w, angleCos)
            : step(colorOuter.w, angleCos);
    }
    return colorOuter.rgb * weight;
}

vec3 he_LocalLighting(vec3 positionVS, vec3 normalVS) {
    float normalSquared = dot(normalVS, normalVS);
    if (he_LightCount == 0 || !(normalSquared > 0.0)) return vec3(0.0);
    vec3 n = normalVS * inversesqrt(normalSquared);
    vec3 light = vec3(0.0);
    for (int i = 0; i < he_LightCount; ++i) {
        vec3 toLight;
        float falloff;
        vec3 radiance = he_LightRadiance(i, positionVS, toLight, falloff);
        light += radiance * max(dot(n, toLight), 0.0);
    }
    return light;
}
