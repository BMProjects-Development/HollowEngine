uniform sampler3D he_Scattering;
uniform sampler3D he_Radiance;
uniform vec3 he_SunDirection;
uniform float he_TintAlpha;
flat in int he_Slice;
out vec2 result;

void main() {
    vec3 dims = vec3(textureSize(he_Scattering, 1));
    vec3 cell = vec3(gl_FragCoord.xy, float(he_Slice) + 0.5);
    vec3 uvw = cell / dims;
    float occupied = 0.0;
    for (int i = 0; i < 8; ++i) {
        vec3 corner = (floor(cell) + vec3(i & 1, (i >> 1) & 1, i >> 2)) / dims;
        float density = textureLod(he_Scattering, corner, 1.0).a;
        vec3 emission = textureLod(he_Radiance, corner, 1.0).rgb;
        occupied = max(occupied, max(density, max(emission.r, max(emission.g, emission.b))));
    }
    float tau = 0.0;
    if (he_TintAlpha > 0.0 && occupied > 0.0) {
        float distance = he_ShadowStep(he_SunDirection);
        vec3 stepUV = he_SunDirection * distance;
        for (int i = 0; i < HE_SHADOW_STEPS; ++i) {
            uvw += 0.5 * stepUV;
            if (any(greaterThan(abs(uvw - 0.5), vec3(0.5)))) break;
            tau += textureLod(he_Scattering, uvw, 1.0).a * distance;
            uvw += 0.5 * stepUV;
            stepUV *= HE_SHADOW_GROWTH;
            distance *= HE_SHADOW_GROWTH;
        }
    }
    result = vec2(exp(-tau * he_TintAlpha), float(occupied > 0.0));
}
