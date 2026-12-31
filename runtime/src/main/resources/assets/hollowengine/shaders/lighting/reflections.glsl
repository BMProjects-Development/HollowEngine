float he_ClipRay(float origin, float slope, float end) {
    return slope < 0.0 ? min(end, -origin / slope) : end;
}

float he_SceneZ(vec3 ndc) {
    return 2.0 * textureLod(he_SceneDepth, ndc.xy * 0.5 + 0.5, 0.0).r - 1.0;
}

float he_DepthGap(vec3 ndc) {
    vec4 scene = he_InverseProjection * vec4(ndc.xy, he_SceneZ(ndc), 1.0);
    vec4 ray = he_InverseProjection * vec4(ndc, 1.0);
    return abs(scene.z / scene.w - ray.z / ray.w);
}

vec3 he_ReflectedColor(vec2 uv, float radius) {
    vec3 sum = he_Linear(textureLod(he_SceneColor, uv, 0.0).rgb);
    if (radius < 0.5) return sum;
    vec2 spread = radius / vec2(textureSize(he_SceneColor, 0));
    float depth = textureLod(he_SceneDepth, uv, 0.0).r;
    float total = 1.0;
    for (int i = 0; i < 4; ++i) {
        vec2 tap = uv + spread * vec2(i < 2 ? -1.0 : 1.0, i % 2 == 0 ? -1.0 : 1.0);
        float other = textureLod(he_SceneDepth, tap, 0.0).r;
        float weight = 1.0 - smoothstep(0.0, max(0.25 * (1.0 - depth), 1e-6), abs(depth - other));
        sum += weight * he_Linear(textureLod(he_SceneColor, tap, 0.0).rgb);
        total += weight;
    }
    return sum / total;
}

vec4 he_FilterReflection(vec2 uv, float distancePx, float confidence, float roughness) {
    float weight = confidence * (1.0 - smoothstep(0.0, he_MaxReflectionRoughness, roughness));
    if (weight <= 0.0) return vec4(0.0);
    float radius = min(roughness * roughness * distancePx, 12.0);
    vec3 color = he_ReflectedColor(uv, radius);
    float luminance = dot(color, vec3(0.2126, 0.7152, 0.0722));
    weight *= mix(1.0, confidence, clamp(luminance, 0.0, 1.0));
    return vec4(color, weight);
}

float he_ScreenConfidence(vec2 hit) {
    vec2 visibility = 1.0 - smoothstep(vec2(0.52, 0.28), vec2(1.0), abs(hit));
    return visibility.x * visibility.y;
}

HeReflection he_TraceReflection(HeSurface s, vec3 n, vec3 pos) {
    HeReflection result = HeReflection(vec4(0.0), vec4(0.0));
    if (he_Studio || he_ReflectionSteps <= 0 || s.occlusion == 0.0) return result;
    float base = clamp(s.roughness, 0.0, 1.0);
    float coat = s.coat > 0.0 ? clamp(s.coatRoughness, 0.0, 1.0) : 1.0;
    if (min(base, coat) >= he_MaxReflectionRoughness) return result;
    vec3 v = he_ViewDirection(pos);
    if (dot(n, v) <= 0.0) return result;
    vec3 ray = reflect(-v, n);
    vec2 size = vec2(textureSize(he_SceneDepth, 0));
    float footprint = max(abs(pos.z), 0.1) / max(abs(ProjMat[1][1]) * size.y, 1.0);
    vec4 p = ProjMat * vec4(pos + n * (2.0 * footprint), 1.0);
    vec4 d = ProjMat * vec4(ray, 0.0);
    if (p.w <= 0.0) return result;
    const float maxDistance = 64.0;
    float end = maxDistance;
    for (int axis = 0; axis < 3; ++axis) {
        end = he_ClipRay(p.w + p[axis], d.w + d[axis], end);
        end = he_ClipRay(p.w - p[axis], d.w - d[axis], end);
    }
    vec4 q = p + d * end;
    if (end <= 0.0 || q.w <= 0.0) return result;
    vec3 origin = p.xyz / p.w;
    vec3 span = q.xyz / q.w - origin;
    float pixels = length(span.xy * size * 0.5);
    if (pixels < 1.0) return result;

    int count = min(he_ReflectionSteps, int(ceil(pixels)));
    float previous = 0.0;
    float front = he_SceneZ(origin) - origin.z;
    if (front < 0.0) return result;
    float stride = min(float(count) / pixels, 1.0);
    for (int i = 1; i <= count; ++i) {
        float t = float(i) / float(count);
        float current = mix(t * t, t, stride);
        vec3 hit = origin + current * span;
        float back = he_SceneZ(hit) - hit.z;
        if (back < 0.0) {
            for (int j = 0; j < 10 && (current - previous) * pixels > 1.0; ++j) {
                float middle = 0.5 * (current + previous);
                vec3 probe = origin + middle * span;
                float gap = he_SceneZ(probe) - probe.z;
                if (gap < 0.0) {
                    current = middle;
                    back = gap;
                } else {
                    previous = middle;
                    front = gap;
                }
            }
            current = mix(previous, current, front / (front - back));
            hit = origin + current * span;
            float thickness = 0.05 + 6.0 * footprint;
            float confidence = 1.0 - smoothstep(thickness, 2.0 * thickness, he_DepthGap(hit));
            confidence *= he_ScreenConfidence(hit.xy);
            float travel = end * current * p.w / mix(q.w, p.w, current);
            confidence *= 1.0 - smoothstep(0.75 * maxDistance, maxDistance, travel);
            if (confidence <= 0.0) return result;
            vec2 uv = hit.xy * 0.5 + 0.5;
            result.base = he_FilterReflection(uv, current * pixels, confidence, base);
            result.coat = base == coat ? result.base : he_FilterReflection(uv, current * pixels, confidence, coat);
            return result;
        }
        previous = current;
        front = back;
    }
    return result;
}
