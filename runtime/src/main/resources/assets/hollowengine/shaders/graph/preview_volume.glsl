float sg_box_exit(vec3 p, vec3 ray) {
    vec3 exits = (1.0 - p * sign(ray)) / max(abs(ray), vec3(1e-6));
    return min(min(exits.x, exits.y), exits.z);
}

float sg_box_distance(vec3 p, out vec3 normal) {
    vec3 q = abs(p) - 0.5;
    vec3 outside = max(q, vec3(0.0));
    float d = max(q.x, max(q.y, q.z));
    vec3 axis = q.x == d ? vec3(1.0, 0.0, 0.0) : (q.y == d ? vec3(0.0, 1.0, 0.0) : vec3(0.0, 0.0, 1.0));
    normal = sign(p) * (d > 0.0 ? normalize(outside) : axis);
    return length(outside) + min(0.0, d);
}

vec2 sg_volume_uv(vec3 p, vec3 n, bool sphere) {
    if (sphere) {
        float u = dot(n.xz, n.xz) > 0.0 ? fract(atan(n.z, n.x) / 6.2831853) : 0.0;
        return vec2(u, 0.5 - asin(clamp(n.y, -1.0, 1.0)) / 3.1415927);
    }
    vec3 axis = abs(n);
    if (axis.x >= max(axis.y, axis.z)) return vec2(-sign(n.x) * p.z, -p.y) + 0.5;
    return (axis.y >= axis.z ? vec2(p.x, sign(n.y) * p.z) : vec2(sign(n.z) * p.x, -p.y)) + 0.5;
}

float sg_preview_sdf(vec3 p, bool sphere, out vec3 n) {
    if (!sphere) return sg_box_distance(p, n);
    n = p / max(length(p), 1e-6);
    return length(p) - 0.5;
}

vec4 sg_preview_volume(float thickness, bool shell, bool sphere, bool selfShadow, vec3 view) {
    mat3 model = mat3(PreviewModel);
    vec3 ray = transpose(model) * -view;
    vec3 entry = PreviewFlat > 0.5 ? vec3(objectPosition.xy, 1.0) : objectPosition;
    float span = sphere ? -2.0 * dot(entry, ray) : sg_box_exit(entry, ray);
    float scale = 0.5 + max(thickness, 0.0);
    const int steps = 48;
    float ds = scale * max(0.0, span) / float(steps);
    vec3 radiance = vec3(0.0);
    float visibility = 1.0;
    vec3 light = normalize(vec3(0.5, 1.0, 0.6));
    vec3 localLight = transpose(model) * light;
    vec3 footprint = max(vec3(scale * 2.0) / max(min(PreviewSize.x, PreviewSize.y), 1.0), abs(ray) * ds);
    for (int i = 0; i < steps; i++) {
        float distanceAlongRay = ds * (float(i) + 0.5);
        vec3 p = entry * scale + ray * distanceAlongRay;
        vec3 n;
        float sdf = sg_preview_sdf(p, sphere, n);
        float boundary = shell ? thickness - abs(sdf) : -sdf;
        if (boundary <= 0.0) continue;
        vec3 generated = p + 0.5;
        vec2 uv = sg_volume_uv(p, n, sphere);
        vec3 relative = PreviewFlat > 0.5 ? vec3(p.xy, p.z - scale - 1.0) : relativePosition * scale - distanceAlongRay * view;
        float density, g;
        vec3 albedo, emission;
        sg_volume(p, generated, model * p, relative, view, boundary, abs(sdf), model * n, uv,
                  fract(PreviewTime), clamp(1.0 - generated.z, 0.0, 1.0), vec4(1.0), footprint, density, albedo, g, emission);
        float sky = 1.0;
        if (selfShadow && density > 0.0) {
            float tau = 0.0;
            float stepLength = 0.06;
            float travel = 0.0;
            for (int j = 0; j < 3; ++j) {
                vec3 q = p + localLight * (travel + 0.5 * stepLength);
                vec3 qNormal;
                float d = sg_preview_sdf(q, sphere, qNormal);
                float edge = shell ? thickness - abs(d) : -d;
                if (edge > 0.0) {
                    float sigma, phase;
                    vec3 color, glow;
                    vec3 shift = model * (q - p);
                    sg_volume(q, q + 0.5, model * q, relative + shift, normalize(view - shift), edge, abs(d),
                              model * qNormal, sg_volume_uv(q, qNormal, sphere), fract(PreviewTime),
                              clamp(0.5 - q.z, 0.0, 1.0), vec4(1.0), max(footprint, abs(localLight) * stepLength),
                              sigma, color, phase, glow);
                    tau += sigma * stepLength;
                }
                travel += stepLength;
                stepLength *= 2.0;
            }
            sky = exp(-tau);
        }
        float phase = (1.0 - g * g) / pow(max(1.0 + g * g + 2.0 * g * dot(light, view), 1e-4), 1.5);
        vec3 scattering = albedo * density * (0.28 + 0.72 * phase * sky);
        float attenuation = exp(-density * ds);
        float integral = density * ds < 1e-4 ? ds : (1.0 - attenuation) / density;
        radiance += visibility * (scattering + emission) * integral;
        visibility *= attenuation;
        if (visibility < 0.001) break;
    }
    return vec4(pow(radiance + visibility * pow(sg_checker(), vec3(2.2)), vec3(1.0 / 2.2)), 1.0);
}
