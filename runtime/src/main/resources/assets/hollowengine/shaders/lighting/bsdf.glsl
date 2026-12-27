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

vec3 he_Fresnel(vec3 f0, float vh) {
    return f0 + (1.0 - f0) * pow(1.0 - clamp(vh, 0.0, 1.0), 5.0);
}

float he_GGX(float roughness, float nh, float nv, float nl) {
    float a = max(0.0025, roughness * roughness);
    float a2 = a * a;
    float d = nh * nh * (a2 - 1.0) + 1.0;
    float distribution = a2 / (3.14159265 * d * d);
    float lambdaV = nl * sqrt(nv * nv * (1.0 - a2) + a2);
    float lambdaL = nv * sqrt(nl * nl * (1.0 - a2) + a2);
    return distribution * 0.5 / max(lambdaV + lambdaL, 0.00001);
}

vec3 he_Brdf(HeSurface s, vec3 n, vec3 v, vec3 l) {
    float nl = max(dot(n, l), 0.0);
    if (nl <= 0.0) return vec3(0.0);
    float nv = max(dot(n, v), 0.00001);
    vec3 h = normalize(v + l);
    float nh = clamp(dot(n, h), 0.0, 1.0);
    float vh = clamp(dot(v, h), 0.0, 1.0);
    float f = (s.ior - 1.0) / (s.ior + 1.0);
    vec3 fresnel = he_Fresnel(mix(vec3(f * f), s.baseColor, s.metallic), vh);
    vec3 diffuse = (1.0 - fresnel) * (1.0 - s.metallic) * s.baseColor / 3.14159265;
    vec3 specular = fresnel * he_GGX(s.roughness, nh, nv, nl);
    vec3 coat = s.coat * he_Fresnel(vec3(0.04), vh);
    return nl * ((diffuse + specular) * (1.0 - coat) + coat * he_GGX(s.coatRoughness, nh, nv, nl));
}
