vec3 he_MappedNormal(vec3 pos, vec2 uv, vec3 geometry, vec3 sampleNormal) {
    vec3 n = normalize(geometry);
    vec3 dp1 = dFdx(pos), dp2 = dFdy(pos);
    vec2 duv1 = dFdx(uv), duv2 = dFdy(uv);
    float det = duv1.x * duv2.y - duv1.y * duv2.x;
    vec3 t = (dp1 * duv2.y - dp2 * duv1.y) * sign(det);
    t -= n * dot(t, n);
    if (dot(t, t) < 1e-20 || dot(sampleNormal, sampleNormal) < 1e-10) return n;
    t = normalize(t);
    vec3 b = cross(n, t) * sign(det) * sign(dot(cross(dp1, dp2), n));
    return normalize(mat3(t, b, n) * sampleNormal);
}
