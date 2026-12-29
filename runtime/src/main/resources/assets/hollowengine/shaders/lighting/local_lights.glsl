ivec3 he_ClusterCell(vec3 positionVS) {
    vec4 clip = he_ClusterProjection * vec4(positionVS, 1.0);
    vec2 screen = clip.xy / max(clip.w, 1e-30) * 0.5 + 0.5;
    float depthVS = -positionVS.z;
    if (he_ClusterDepth.z > 0.5) depthVS = log2(max(1e-30, depthVS));
    vec3 address = vec3(screen * vec2(he_ClusterGrid.xy), depthVS * he_ClusterDepth.x + he_ClusterDepth.y);
    return ivec3(clamp(address, vec3(0.0), vec3(he_ClusterGrid.xyz - ivec3(1))));
}

ivec2 he_LightRange(vec3 positionVS) {
    ivec3 cell = he_ClusterCell(positionVS);
    int slot = 2 * ((cell.z * he_ClusterGrid.y + cell.y) * he_ClusterGrid.x + cell.x);
    return ivec2(int(texelFetch(he_Clusters, slot).r), int(texelFetch(he_Clusters, slot + 1).r));
}

int he_LightIndex(ivec2 span, int i) {
    int slot = i < span.y ? span.x + i : he_GlobalLights.x + (i - span.y);
    return int(texelFetch(he_Clusters, slot).r);
}

vec3 he_ClusterColor(int count) {
    float x = clamp(log2(float(count) + 1.0) / 8.0, 0.0, 1.0);
    return clamp(vec3(2.0 * x - 0.5, 1.0 - abs(2.0 * x - 1.0), 1.0 - 2.0 * x), 0.0, 1.0);
}

vec3 he_LightRadiance(int i, vec3 positionVS, out vec3 toLight, out float falloff) {
    vec4 source = texelFetch(he_Lights, i * 3);
    vec3 offsetVS = source.xyz - positionVS;
    float distanceSquared = dot(offsetVS, offsetVS);
    float radiusSquared = source.w * source.w;
    toLight = vec3(0.0);
    falloff = 0.0;
    if (distanceSquared >= radiusSquared || distanceSquared == 0.0) return vec3(0.0);
    toLight = offsetVS * inversesqrt(distanceSquared);
    vec4 axisInner = texelFetch(he_Lights, i * 3 + 1);
    vec4 colorOuter = texelFetch(he_Lights, i * 3 + 2);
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

vec3 he_DebugClusters(ivec2 span, int count, vec3 positionVS) {
    if (he_ClusterGrid.w == 1) return he_ClusterColor(count);
    if (he_ClusterGrid.w == 3) {
        ivec3 cell = he_ClusterCell(positionVS);
        return vec3(0.1) + mod(vec3(cell), 2.0) * 0.6;
    }
    int hits = 0;
    for (int i = 0; i < count; ++i) {
        vec3 l;
        float falloff;
        vec3 radiance = he_LightRadiance(he_LightIndex(span, i), positionVS, l, falloff);
        if (dot(radiance, radiance) > 0.0) ++hits;
    }
    return he_ClusterColor(hits);
}

vec3 he_LocalLighting(vec3 positionVS, vec3 normalVS) {
    float normalSquared = dot(normalVS, normalVS);
    if (he_LightCount == 0 || !(normalSquared > 0.0)) return vec3(0.0);
    vec3 n = normalVS * inversesqrt(normalSquared);
    vec3 light = vec3(0.0);
    ivec2 span = he_LightRange(positionVS);
    int count = span.y + he_GlobalLights.y;
    if (he_ClusterGrid.w != 0) return he_DebugClusters(span, count, positionVS);
    for (int i = 0; i < count; ++i) {
        vec3 toLight;
        float falloff;
        vec3 radiance = he_LightRadiance(he_LightIndex(span, i), positionVS, toLight, falloff);
        light += radiance * max(dot(n, toLight), 0.0);
    }
    return light;
}
