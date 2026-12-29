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

int he_CubeFace(vec3 d) {
    vec3 a = abs(d);
    if (a.x >= max(a.y, a.z)) return d.x > 0.0 ? 0 : 1;
    if (a.y >= a.z) return d.y > 0.0 ? 2 : 3;
    return d.z > 0.0 ? 4 : 5;
}

vec3 he_ShadowReceiver(vec3 positionVS, vec3 normalVS) {
    if (he_GlobalLights.z == 0) return vec3(0.0);
    vec3 plane = cross(dFdx(positionVS), dFdy(positionVS));
    float area2 = dot(plane, plane);
    return he_ShadowViewToWorld * (area2 > 0.0 ? plane * inversesqrt(area2) : normalVS);
}

vec4 he_ShadowTap(vec2 delta, vec2 texel, vec2 depthSlope) {
    return vec4(delta * texel, 0.0, dot(depthSlope, delta));
}

vec3 he_ShadowVisibility(int i, vec3 positionVS, vec3 receiver) {
    int record = he_LightCount * 3 + i * 27;
    vec4 originRange = texelFetch(he_Lights, record);
    vec3 ray = positionVS - originRange.xyz;
    float dist = length(ray);
    if (dist >= originRange.w || dist <= 0.0) return vec3(1.0);
    vec4 filterData = texelFetch(he_Lights, record + 1);
    vec4 info = texelFetch(he_Lights, record + 2);
    vec3 direction = he_ShadowViewToWorld * ray;
    int face = info.y > 1.0 ? he_CubeFace(direction) : 0;
    int offset = record + 3 + face * 4;
    vec4 tile = texelFetch(he_Lights, offset);
    vec3 rowX = texelFetch(he_Lights, offset + 1).xyz;
    vec3 rowY = texelFetch(he_Lights, offset + 2).xyz;
    vec3 forward = texelFetch(he_Lights, offset + 3).xyz;
    float w = dot(forward, direction);
    if (w <= 0.0) return vec3(1.0);
    float footprint = w * info.z;
    vec2 uv = vec2(dot(rowX, direction), dot(rowY, direction)) / w * 0.5 + 0.5;
    if (any(greaterThan(abs(uv - 0.5), vec2(0.5)))) return vec3(1.0);
    float depth = 0.5 * (info.w + tile.w / w) + 0.5;
    if (depth <= 0.0 || depth >= 1.0) return vec3(1.0);

    float planeDistance = dot(receiver, direction);
    float invDistance = sign(planeDistance) / max(abs(planeDistance), footprint);
    vec2 slope = vec2(dot(rowX, receiver), dot(rowY, receiver)) * (0.5 * info.x * info.z);
    vec2 depthSlope = slope * (0.5 * tile.w * info.z * invDistance);
    vec2 pixel = clamp(uv * info.x, vec2(3.0), vec2(info.x - 3.0));
    depth += dot(depthSlope, pixel - uv * info.x);
    depth -= abs(depthSlope.x) + abs(depthSlope.y) + 3.0e-7;
    vec2 texel = 1.0 / vec2(textureSize(he_ShadowAtlas, 0).xy);
    vec4 center = vec4((tile.xy + pixel) * texel, tile.z, depth);
    float visibility = texture(he_ShadowAtlas, center);
    float radius = min(filterData.w / max(footprint, 1e-6), 2.45);
    if (radius > 0.25) {
        vec4 tapX = he_ShadowTap(radius * vec2(0.92, 0.38), texel, depthSlope);
        vec4 tapY = he_ShadowTap(radius * vec2(-0.38, 0.92), texel, depthSlope);
        visibility += texture(he_ShadowAtlas, center + tapX);
        visibility += texture(he_ShadowAtlas, center - tapX);
        visibility += texture(he_ShadowAtlas, center + tapY);
        visibility += texture(he_ShadowAtlas, center - tapY);
        visibility *= 0.2;
    }
    float fade = smoothstep(0.9 * originRange.w, originRange.w, dist);
    return mix(filterData.rgb, vec3(1.0), mix(visibility, 1.0, fade));
}

vec3 he_LightRadiance(int i, vec3 positionVS, vec3 normalVS, vec3 receiver, out vec3 toLight, out float falloff) {
    vec4 source = texelFetch(he_Lights, i * 3);
    vec3 offsetVS = source.xyz - positionVS;
    float distanceSquared = dot(offsetVS, offsetVS);
    float radiusSquared = source.w * source.w;
    toLight = vec3(0.0);
    falloff = 0.0;
    if (distanceSquared >= radiusSquared || distanceSquared == 0.0) return vec3(0.0);
    if (he_ClusterGrid.w == 0 && dot(offsetVS, normalVS) <= 0.0) return vec3(0.0);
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
    vec3 radiance = colorOuter.rgb * weight;
    if (weight > 0.0 && i < he_GlobalLights.z && he_ClusterGrid.w == 0) {
        radiance *= he_ShadowVisibility(i, positionVS, receiver);
    }
    return radiance;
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
        vec3 radiance = he_LightRadiance(he_LightIndex(span, i), positionVS, vec3(0.0), vec3(0.0), l, falloff);
        if (dot(radiance, radiance) > 0.0) ++hits;
    }
    return he_ClusterColor(hits);
}

vec3 he_LocalLighting(vec3 positionVS, vec3 normalVS) {
    vec3 receiver = he_ShadowReceiver(positionVS, normalVS);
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
        vec3 radiance = he_LightRadiance(he_LightIndex(span, i), positionVS, n, receiver, toLight, falloff);
        light += radiance * max(dot(n, toLight), 0.0);
    }
    return light;
}
