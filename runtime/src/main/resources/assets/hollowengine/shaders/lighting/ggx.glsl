vec3 he_Fresnel(vec3 f0, float vh) {
    return f0 + (1.0 - f0) * pow(1.0 - clamp(vh, 0.0, 1.0), 5.0);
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
