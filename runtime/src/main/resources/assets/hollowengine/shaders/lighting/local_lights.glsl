vec3 he_ProjectionLinear(vec3 rgb) {
    return mix(rgb / 12.92, pow(max((rgb + 0.055) / 1.055, vec3(0.0)), vec3(2.4)), step(vec3(0.04045), rgb));
}

vec4 he_ProjectionFrame(vec4 region, vec4 windowUV, inout vec4 meta) {
    if (meta.x <= 0.0 || all(equal(windowUV, vec4(0.0, 0.0, 1.0, 1.0)))) return region;
    vec2 start = round(region.zw * clamp(windowUV.xy, 0.0, 1.0));
    vec2 end = round(region.zw * clamp(windowUV.xy + windowUV.zw, 0.0, 1.0));
    vec2 size = abs(end - start);
    if (min(size.x, size.y) < 1.0) {
        meta = vec4(0.0);
        return vec4(0.0);
    }
    float level = floor(log2(min(size.x, size.y)));
    float stepSize = exp2(level);
    vec2 cells = floor(max(start, end) / stepSize) - ceil(min(start, end) / stepSize);
    meta.w = min(meta.w, min(cells.x, cells.y) < 1.0 ? level - 1.0 : level);
    return vec4(region.xy + start, end - start);
}

vec4 he_ProjectionSample(vec4 region, vec4 meta, vec2 uv, float lod) {
    if (meta.x <= 0.0) return vec4(0.0);
    lod = clamp(lod, 0.0, meta.w);
    float stepSize = exp2(ceil(lod));
    vec2 end = region.xy + region.zw;
    vec2 low = (ceil(min(region.xy, end) / stepSize) + 0.5) * stepSize;
    vec2 high = (floor(max(region.xy, end) / stepSize) - 0.5) * stepSize;
    vec2 pixel = clamp(region.xy + uv * region.zw, low, high);
    if (meta.y > 0.0 && lod == 0.0) pixel = floor(pixel) + 0.5;
    return textureLod(he_ProjectionAtlas, vec3(pixel / vec2(textureSize(he_ProjectionAtlas, 0).xy), meta.z), lod);
}

ivec3 he_Cell(vec3 positionVS, ivec3 dims, vec3 depthParams) {
    vec4 clip = he_ClusterProjection * vec4(positionVS, 1.0);
    vec2 screen = clip.xy / max(clip.w, 1e-30) * 0.5 + 0.5;
    float depthVS = -positionVS.z;
    if (depthParams.z > 0.5) depthVS = log2(max(1e-30, depthVS));
    vec3 address = vec3(screen * vec2(dims.xy), depthVS * depthParams.x + depthParams.y);
    return ivec3(clamp(address, vec3(0.0), vec3(dims - ivec3(1))));
}

ivec3 he_ClusterCell(vec3 positionVS) {
    return he_Cell(positionVS, he_ClusterGrid.xyz, he_ClusterDepth);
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

struct HeLightReceiver {
    vec3 normalWS;
    vec3 dx;
    vec3 dy;
    vec3 dz;
};

HeLightReceiver he_ShadowReceiver(vec3 positionVS, vec3 normalVS) {
    HeLightReceiver receiver = HeLightReceiver(vec3(0.0), dFdx(positionVS), dFdy(positionVS), vec3(0.0));
    if (he_GlobalLights.z == 0 || he_LightCount == 0) return receiver;
    vec3 plane = cross(receiver.dx, receiver.dy);
    float area2 = dot(plane, plane);
    receiver.normalWS = he_ShadowViewToWorld * (area2 > 0.0 ? plane * inversesqrt(area2) : normalVS);
    return receiver;
}

vec4 he_ShadowTap(vec2 delta, vec2 texel, vec2 depthSlope) {
    return vec4(delta * texel, 0.0, dot(depthSlope, delta));
}

float he_VolumeShadowTap(vec4 center, float t, float slopeW, vec3 gradient,
                         vec2 spread, vec2 room, vec2 texel) {
    float ratio = 1.0 + t * slopeW;
    vec3 offset = gradient * (t / max(ratio, 1e-6));
    float depth = center.w + offset.z;
    depth = ratio > 0.0 && depth < 1.0 ? max(depth, 0.0) : 0.0;
    vec2 shift = clamp(offset.xy + spread, -room, room) * texel;
    return texture(he_ShadowAtlas, vec4(center.xy + shift, center.z, depth));
}

vec3 he_ShadowVisibility(int i, vec3 positionVS, HeLightReceiver sampleArea) {
    vec3 receiver = sampleArea.normalWS;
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
    float radius = min(filterData.w / max(footprint, 1e-6), 2.45);
    vec2 pixel = clamp(uv * info.x, vec2(3.0), vec2(info.x - 3.0));
    depth += dot(depthSlope, pixel - uv * info.x);
    depth -= abs(depthSlope.x) + abs(depthSlope.y) + 3.0e-7;
    vec2 texel = 1.0 / vec2(textureSize(he_ShadowAtlas, 0).xy);
    vec4 center = vec4((tile.xy + pixel) * texel, tile.z, depth);
    float visibility = texture(he_ShadowAtlas, center);
    bool volume = receiver == vec3(0.0);
    if (volume || radius > 0.25) {
        if (volume) {
            vec2 room = min(pixel, info.x - pixel) - 0.55;
            float width = max(length(sampleArea.dx), length(sampleArea.dy));
            radius = min(max(radius, 0.45 * width / max(footprint, 1e-6)), min(6.0, min(room.x, room.y)));
            vec3 delta = he_ShadowViewToWorld * sampleArea.dz;
            float dw = dot(forward, delta);
            vec2 dp = (vec2(dot(rowX, delta), dot(rowY, delta)) - (uv * 2.0 - 1.0) * dw) * (0.5 * info.x / w);
            float dz = -0.5 * tile.w * dw / (w * w);
            vec2 along = dp * inversesqrt(max(dot(dp, dp), 1e-10));
            if (dot(dp, dp) < 1e-10) along = vec2(1.0, 0.0);
            vec2 across = vec2(-along.y, along.x);
            vec2 axial = along * max(0.0, radius - 0.5 * length(dp));
            vec2 lateral = across * (radius * inversesqrt(1.0 + dot(dp, dp) / max(4.0 * radius * radius, 1e-8)));
            vec2 a = 0.8 * axial + 0.45 * lateral;
            vec2 b = 0.4 * axial - 0.9 * lateral;
            vec3 gradient = vec3(dp, dz);
            float slopeW = dw / w;
            visibility += he_VolumeShadowTap(center,  0.4, slopeW, gradient,  a, room, texel);
            visibility += he_VolumeShadowTap(center, -0.4, slopeW, gradient, -a, room, texel);
            visibility += he_VolumeShadowTap(center,  0.2, slopeW, gradient,  b, room, texel);
            visibility += he_VolumeShadowTap(center, -0.2, slopeW, gradient, -b, room, texel);
        } else {
            vec4 tapX = he_ShadowTap(radius * vec2(0.92, 0.38), texel, depthSlope);
            vec4 tapY = he_ShadowTap(radius * vec2(-0.38, 0.92), texel, depthSlope);
            visibility += texture(he_ShadowAtlas, center + tapX);
            visibility += texture(he_ShadowAtlas, center - tapX);
            visibility += texture(he_ShadowAtlas, center + tapY);
            visibility += texture(he_ShadowAtlas, center - tapY);
        }
        visibility *= 0.2;
    }
    float fade = smoothstep(0.9 * originRange.w, originRange.w, dist);
    return mix(filterData.rgb, vec3(1.0), mix(visibility, 1.0, fade));
}

vec3 he_ProjectedLight(int address, vec3 ray, vec3 axis, HeLightReceiver receiver) {
    float depth = dot(ray, axis);
    if (depth <= 0.0) return vec3(0.0);
    int record = he_LightCount * 3 + he_GlobalLights.z * 27 + address;
    vec4 horizontal = texelFetch(he_Lights, record);
    vec3 rowX = horizontal.xyz;
    vec4 vertical = texelFetch(he_Lights, record + 1);
    vec3 rowY = vertical.xyz;
    vec2 offset = vec2(dot(ray, rowX), dot(ray, rowY)) / depth;
    if (any(greaterThan(abs(offset), vec2(0.5)))) return vec3(0.0);

    vec4 region = texelFetch(he_Lights, record + 2);
    vec4 meta = texelFetch(he_Lights, record + 3);
    if (vertical.w > 0.0) region = he_ProjectionFrame(region, texelFetch(he_Lights, record + 4), meta);
    vec3 du = (rowX - offset.x * axis) * (region.z / depth);
    vec3 dv = (rowY - offset.y * axis) * (region.w / depth);
    vec2 dx = vec2(dot(receiver.dx, du), dot(receiver.dx, dv));
    vec2 dy = vec2(dot(receiver.dy, du), dot(receiver.dy, dv));
    float lod = 0.5 * log2(max(1.0, max(dot(dx, dx), dot(dy, dy))));
    vec4 pixel = he_ProjectionSample(region, meta, offset + 0.5, lod);
    return (horizontal.w > 0.0 ? pixel.rgb : he_ProjectionLinear(pixel.rgb)) * pixel.a;
}

vec3 he_LightRadiance(int i, vec3 positionVS, vec3 normalVS, HeLightReceiver receiver, out vec3 toLight, out float falloff) {
    vec4 source = texelFetch(he_Lights, i * 3);
    vec3 offsetVS = source.xyz - positionVS;
    float distanceSquared = dot(offsetVS, offsetVS);
    float radiusSquared = source.w * source.w;
    toLight = vec3(0.0);
    falloff = 0.0;
    if (distanceSquared >= radiusSquared || distanceSquared == 0.0) return vec3(0.0);
    if (he_ClusterGrid.w == 0 && normalVS != vec3(0.0) && dot(offsetVS, normalVS) <= 0.0) return vec3(0.0);
    toLight = offsetVS * inversesqrt(distanceSquared);
    vec4 axisInner = texelFetch(he_Lights, i * 3 + 1);
    vec4 colorOuter = texelFetch(he_Lights, i * 3 + 2);
    float weight = 1.0 - distanceSquared / radiusSquared;
    falloff = 1.0 / (1.0 + distanceSquared);
    weight *= weight * falloff;
    if (axisInner.w < 0.0 && colorOuter.w >= 0.0) {
        int address = int(colorOuter.w) * 65536 + int(-axisInner.w) - 1;
        colorOuter.rgb *= he_ProjectedLight(address, -offsetVS, axisInner.xyz, receiver);
        if (dot(colorOuter.rgb, colorOuter.rgb) == 0.0) return vec3(0.0);
    } else if (dot(axisInner.xyz, axisInner.xyz) > 0.0) {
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

vec3 he_DebugClusters(ivec2 span, int count, vec3 positionVS, HeLightReceiver receiver) {
    if (he_ClusterGrid.w == 1) return he_ClusterColor(count);
    if (he_ClusterGrid.w == 3) {
        ivec3 cell = he_ClusterCell(positionVS);
        return vec3(0.1) + mod(vec3(cell), 2.0) * 0.6;
    }
    int hits = 0;
    for (int i = 0; i < count; ++i) {
        vec3 l;
        float falloff;
        vec3 radiance = he_LightRadiance(he_LightIndex(span, i), positionVS, vec3(0.0), receiver, l, falloff);
        if (dot(radiance, radiance) > 0.0) ++hits;
    }
    return he_ClusterColor(hits);
}

vec3 he_LocalLighting(vec3 positionVS, vec3 normalVS) {
    HeLightReceiver receiver = he_ShadowReceiver(positionVS, normalVS);
    float normalSquared = dot(normalVS, normalVS);
    if (he_LightCount == 0 || !(normalSquared > 0.0)) return vec3(0.0);
    vec3 n = normalVS * inversesqrt(normalSquared);
    vec3 light = vec3(0.0);
    ivec2 span = he_LightRange(positionVS);
    int count = span.y + he_GlobalLights.y;
    if (he_ClusterGrid.w != 0) return he_DebugClusters(span, count, positionVS, receiver);
    for (int i = 0; i < count; ++i) {
        vec3 toLight;
        float falloff;
        vec3 radiance = he_LightRadiance(he_LightIndex(span, i), positionVS, n, receiver, toLight, falloff);
        light += radiance * max(dot(n, toLight), 0.0);
    }
    return light;
}
