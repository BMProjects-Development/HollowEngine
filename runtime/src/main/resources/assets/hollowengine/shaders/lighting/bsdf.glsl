vec3 he_Fresnel(vec3 f0, float vh) {
    return f0 + (1.0 - f0) * pow(1.0 - clamp(vh, 0.0, 1.0), 5.0);
}

vec3 he_EnvironmentFresnel(HeSurface s, float nv) {
    float f = (s.ior - 1.0) / (s.ior + 1.0);
    vec3 f0 = mix(vec3(f * f), s.baseColor, s.metallic);
    float edge = pow(1.0 - clamp(nv, 0.0, 1.0), 5.0);
    return f0 + (max(vec3(1.0 - s.roughness), f0) - f0) * edge;
}

float he_GGX(float roughness, float nh, float nv, float nl, float lightSpread) {
    float a = max(0.0025, roughness * roughness);
    float a2 = mix(a * a, 1.0, lightSpread);
    float d = (1.0 - nh * nh) + nh * nh * a2;
    float distribution = a2 / (3.14159265 * d * d);
    float lambdaV = nl * sqrt(nv * nv * (1.0 - a2) + a2);
    float lambdaL = nv * sqrt(nl * nl * (1.0 - a2) + a2);
    return distribution * 0.5 / max(lambdaV + lambdaL, 0.00001);
}

vec3 he_Brdf(HeSurface s, vec3 n, vec3 v, vec3 l, float lightSpread) {
    float nl = max(dot(n, l), 0.0);
    if (nl <= 0.0) return vec3(0.0);
    float nv = max(dot(n, v), 0.00001);
    vec3 h = v + l;
    h *= inversesqrt(max(dot(h, h), 1e-8));
    float nh = clamp(dot(n, h), 0.0, 1.0);
    float vh = clamp(dot(v, h), 0.0, 1.0);
    float f = (s.ior - 1.0) / (s.ior + 1.0);
    vec3 fresnel = he_Fresnel(mix(vec3(f * f), s.baseColor, s.metallic), vh);
    vec3 diffuse = (1.0 - fresnel) * (1.0 - s.metallic) * s.baseColor / 3.14159265;
    vec3 specular = fresnel * he_GGX(s.roughness, nh, nv, nl, lightSpread);
    vec3 coat = s.coat * he_Fresnel(vec3(0.04), vh);
    return nl * ((diffuse + specular) * (1.0 - coat) + coat * he_GGX(s.coatRoughness, nh, nv, nl, lightSpread));
}
