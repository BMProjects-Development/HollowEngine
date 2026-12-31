struct HeDecals {
    vec4 base;
    vec4 surface;
    vec3 emission;
    float unlit;
};

vec3 he_DecalBase(HeDecals d, vec3 base) {
    return d.base.rgb + base * (1.0 - d.base.a);
}

vec3 he_DecalLitBase(HeDecals d, vec3 base) {
    return he_DecalBase(d, base) / max(1.0 - d.unlit, 1e-6);
}

vec3 he_DecalEncoded(HeDecals d, vec3 base) {
    if (d.base.a <= 0.0) return base;
    return sqrt(max(he_DecalBase(d, base * base), vec3(0.0)));
}

vec2 he_DecalSurface(HeDecals d, vec2 surface) {
    return d.surface.xy + surface * (1.0 - d.surface.zw);
}

vec3 he_DecalSrgb(HeDecals d, vec3 base) {
    if (d.base.a <= 0.0) return base;
    vec3 rgb = max(he_DecalBase(d, he_ProjectionLinear(base)), vec3(0.0));
    return mix(12.92 * rgb, 1.055 * pow(rgb, vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), rgb));
}

int he_DecalIndex(int offset) {
    return int(texelFetch(he_Clusters, he_DecalGrid.w + offset).r);
}

vec3 he_DecalEmission(vec3 base, vec3 emission) {
    if (emission == vec3(0.0)) return base;
    return sqrt(max(base * base + emission, vec3(0.0)));
}

HeDecals he_NoDecals() {
    return HeDecals(vec4(0.0), vec4(0.0), vec3(0.0), 0.0);
}

HeDecals he_Decals(vec3 positionVS) {
    HeDecals d = he_NoDecals();
    if (he_DecalGrid.x == 0) return d;
    vec3 dx = dFdx(positionVS);
    vec3 dy = dFdy(positionVS);
    vec3 normal = cross(dx, dy);
    normal *= inversesqrt(max(dot(normal, normal), 1e-30));
    ivec3 cell = he_Cell(positionVS, he_DecalGrid.xyz, he_DecalDepth);
    int slot = 2 * ((cell.z * he_DecalGrid.y + cell.y) * he_DecalGrid.x + cell.x);
    int localOffset = he_DecalIndex(slot);
    int localEnd = localOffset + he_DecalIndex(slot + 1);
    int globalOffset = he_DecalRanges.y;
    int globalEnd = globalOffset + he_DecalRanges.z;
    while (localOffset < localEnd || globalOffset < globalEnd) {
        int index;
        if (globalOffset >= globalEnd || (localOffset < localEnd && he_DecalIndex(localOffset) < he_DecalIndex(globalOffset))) {
            index = he_DecalIndex(localOffset++);
        } else {
            index = he_DecalIndex(globalOffset++);
        }
        int start = he_DecalRanges.x + index * 13;
        vec4 rowX = texelFetch(he_Lights, start);
        vec4 rowY = texelFetch(he_Lights, start + 1);
        vec4 rowZ = texelFetch(he_Lights, start + 2);
        vec4 p = vec4(positionVS, 1.0);
        vec3 localPos = vec3(dot(rowX, p), dot(rowY, p), dot(rowZ, p));
        if (any(greaterThan(abs(localPos), vec3(1.0)))) continue;
        vec4 axis = texelFetch(he_Lights, start + 3);
        if (axis.w > -1.0 && dot(axis.xyz, normal) < axis.w - 1e-5) continue;
        vec2 uv = vec2(localPos.x, -localPos.y) * 0.5 + 0.5;
        vec4 region = texelFetch(he_Lights, start + 6);
        vec4 meta = texelFetch(he_Lights, start + 7);
        vec4 windowUV = texelFetch(he_Lights, start + 12);
        region = he_ProjectionFrame(region, windowUV, meta);
        vec2 du = vec2(dot(rowX.xyz, dx), dot(rowY.xyz, dx)) * (0.5 * abs(region.zw));
        vec2 dv = vec2(dot(rowX.xyz, dy), dot(rowY.xyz, dy)) * (0.5 * abs(region.zw));
        float lod = 0.5 * log2(max(1.0, max(dot(du, du), dot(dv, dv))));
        vec4 base = he_ProjectionSample(region, meta, uv, lod);
        vec4 tint = texelFetch(he_Lights, start + 4);
        float coverage = clamp(base.a * tint.a, 0.0, 1.0);
        if (coverage <= 0.0) continue;
        vec4 mask = texelFetch(he_Lights, start + 5);
        vec3 rgb = he_ProjectionLinear(base.rgb) * tint.rgb;
        float a = coverage * mask.x;
        d.base = mix(d.base, vec4(rgb * (1.0 - mask.w), 1.0), a);
        d.unlit = mix(d.unlit, mask.w, a);
        d.emission = mix(d.emission, rgb * mask.w, a);
        if (mask.y + mask.z > 0.0) {
            vec4 properties = texelFetch(he_Lights, start + 9);
            vec4 tile = he_ProjectionFrame(texelFetch(he_Lights, start + 8), windowUV, properties);
            vec2 props = he_ProjectionSample(tile, properties, uv, lod).rg;
            d.surface = mix(d.surface, vec4(props, 1.0, 1.0), mask.yzyz * coverage);
        }
        vec4 glow = texelFetch(he_Lights, start + 11);
        if (glow.x > 0.0) {
            vec4 tile = he_ProjectionFrame(texelFetch(he_Lights, start + 10), windowUV, glow);
            d.emission += he_ProjectionSample(tile, glow, uv, lod).rgb * tint.rgb * coverage;
        }
    }
    return d;
}
