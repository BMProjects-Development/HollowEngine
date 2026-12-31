vec3 heMeshWeights(vec3 p, vec3 a, vec3 b, vec3 c) {
    vec3 ab = b - a, ac = c - a, ap = p - a;
    vec3 n = cross(ab, ac);
    float area2 = dot(n, n);
    float v = dot(cross(ap, ac), n);
    float w = dot(cross(ab, ap), n);
    if (area2 > 0.0 && v >= 0.0 && w >= 0.0 && v + w <= area2) {
        return vec3(area2 - v - w, v, w) / area2;
    }
    vec3 bc = c - b, bp = p - b;
    vec3 edge = clamp(vec3(dot(ap, ab), dot(ap, ac), dot(bp, bc)) /
                      max(vec3(dot(ab, ab), dot(ac, ac), dot(bc, bc)), vec3(1e-35)), 0.0, 1.0);
    vec3 d0 = ap - edge.x * ab, d1 = ap - edge.y * ac, d2 = bp - edge.z * bc;
    float dab = dot(d0, d0), dac = dot(d1, d1), dbc = dot(d2, d2);
    if (dab <= dac && dab <= dbc) return vec3(1.0 - edge.x, edge.x, 0.0);
    if (dac <= dbc) return vec3(1.0 - edge.y, 0.0, edge.y);
    return vec3(0.0, 1.0 - edge.z, edge.z);
}

#ifndef HE_MESH_FIELD_BUILD
float heMeshDistance(vec3 p, out vec3 normal, out vec2 uv, out vec3 nearest, float radius) {
    nearest = p;
    normal = vec3(0.0, 1.0, 0.0);
    uv = vec2(0.0);
    ivec3 size = heMeshSize();
    vec3 lo = heMeshMin(), hi = heMeshMax();
    if (any(lessThan(p, lo - radius)) || any(greaterThan(p, hi + radius))) return 1e30;
    bool outside = any(lessThan(p, lo)) || any(greaterThan(p, hi));
    vec3 stepSize = (hi - lo) / vec3(size);
    vec3 q = clamp((p - lo) / stepSize - 0.5, vec3(0.0), vec3(size - 1));
    ivec3 base = ivec3(q);
    vec3 f = fract(q);
    float best = 1e35, signedDistance = 0.0;
    int triangle = -1;
    for (int i = 0; i < 8; ++i) {
        ivec3 offset = (ivec3(i) >> ivec3(0, 1, 2)) & ivec3(1);
        ivec3 cell = min(base + offset, size - 1);
        vec4 seed = texelFetch(he_MeshField, cell, 0);
        if (seed.w == 0.0) continue;
        vec3 delta = p - seed.xyz;
        float d2 = dot(delta, delta);
        if (d2 < best) {
            best = d2;
            triangle = int(abs(seed.w)) - 1;
        }
        vec3 weight = mix(1.0 - f, f, vec3(offset));
        vec3 center = lo + (vec3(cell) + 0.5) * stepSize;
        signedDistance += weight.x * weight.y * weight.z * sign(seed.w) * distance(center, seed.xyz);
    }
    if (triangle < 0) return 1e30;
    int start = triangle * 6;
    vec4 a = texelFetch(he_MeshVertices, start), b = texelFetch(he_MeshVertices, start + 2);
    vec4 c = texelFetch(he_MeshVertices, start + 4);
    vec3 bary = heMeshWeights(p, a.xyz, b.xyz, c.xyz);
    vec4 closest = a * bary.x + b * bary.y + c * bary.z;
    vec4 n = texelFetch(he_MeshVertices, start + 1) * bary.x
           + texelFetch(he_MeshVertices, start + 3) * bary.y
           + texelFetch(he_MeshVertices, start + 5) * bary.z;
    uv = vec2(closest.w, n.w);
    vec3 face = cross(b.xyz - a.xyz, c.xyz - a.xyz);
    if (dot(n.xyz, n.xyz) > 0.0) normal = normalize(n.xyz);
    else if (dot(face, face) > 0.0) normal = normalize(face);
    nearest = closest.xyz;
    return (!outside && signedDistance < 0.0 ? -1.0 : 1.0) * distance(p, nearest);
}
#endif
