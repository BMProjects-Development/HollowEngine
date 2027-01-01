uniform vec3 he_GridSize;
flat in int he_Slice;
layout(location = 0) out vec4 scattering;
layout(location = 1) out vec4 radiance;

void main() {
    vec3 uvw = vec3(gl_FragCoord.xy, float(he_Slice) + 0.5) / he_GridSize;
    HePoint point;
    float d = he_Distance((uvw - 0.5) * he_AxisScale, point, 0.0);
    if (d > 0.0) {
        scattering = vec4(0.0);
        radiance = vec4(0.0);
        return;
    }
    float density, g;
    vec3 color, emission;
    sg_volume(point.local, uvw, vec3(0.0), vec3(0.0), vec3(0.0),
              max(-d, 0.0), abs(d), vec3(0.0), point.uv, point.age,
              point.along, point.tint, 1.0 / he_GridSize, density, color, g, emission);
    scattering = vec4(color * density, density);
    radiance = vec4(emission, g * density);
    if (any(isnan(scattering)) || any(isnan(radiance))) {
        scattering = vec4(0.0);
        radiance = vec4(0.0);
    }
    scattering = min(scattering, vec4(65504.0));
    radiance = clamp(radiance, vec4(-65504.0), vec4(65504.0));
}
