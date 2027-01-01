uniform int he_Beam;
uniform bool he_TestDepth;
uniform vec3 he_Eye;
uniform mat3 he_ViewToWorld;
uniform vec3 he_Ambient;
uniform vec4 he_LightOrigin;
uniform bool he_UseWorld;
uniform vec3 he_SkyDirection;
flat in int he_Slice;
layout(location = 0) out vec4 he_Medium;

float he_Phase(float cosine, float g, float falloff, float area) {
    float width = 1.0 - abs(g);
    float angularVariance = min(1.0, (0.25 + 0.25 * area) * falloff);
    float filtered = sign(g) * (1.0 - sqrt(width * width + g * g * angularVariance));
    float q = max(1e-5, 1.0 + filtered * filtered - 2.0 * filtered * clamp(cosine, -1.0, 1.0));
    return 0.25 * (1.0 - filtered * filtered) * inversesqrt(q) / q;
}

vec3 he_Incident(vec3 pos, vec3 ray, HeLightReceiver footprint, float g, float ds) {
    if (he_LightCount <= 0) return vec3(0.0);
    float area = dot(footprint.dx, footprint.dx) + dot(footprint.dy, footprint.dy) + ds * ds;
    if (he_Beam >= 0) {
        vec3 toSource;
        float falloff;
        vec3 light = he_LightRadiance(he_Beam, pos, vec3(0.0), footprint, toSource, falloff);
        return light * he_Phase(dot(ray, toSource), g, falloff, area);
    }
    ivec2 span = he_LightRange(pos);
    int count = span.y + he_GlobalLights.y;
    vec3 incoming = vec3(0.0);
    for (int j = 0; j < count; ++j) {
        vec3 toSource;
        float falloff;
        vec3 light = he_LightRadiance(he_LightIndex(span, j), pos, vec3(0.0), footprint, toSource, falloff);
        incoming += light * he_Phase(dot(ray, toSource), g, falloff, area);
    }
    return incoming;
}

vec3 he_GeneratedScale() {
#ifdef HE_MESH_GEOMETRY
    return 1.0 / max(vec3(1e-6), heMeshMax() - heMeshMin());
#else
    if (he_Shape == HE_LIGHT) return vec3(0.5 / he_Parameters.x);
    if (he_Shape == HE_SEGMENT) {
        float width = 2.0 * max(he_Parameters.x, he_Parameters.y);
        return vec3(1.0 / max(width, 1e-6), 1.0 / max(width, 1e-6), abs(he_Path.y - he_Path.x) / he_Parameters.z);
    }
    return vec3(1.0);
#endif
}

vec3 he_WorldFill(vec3 relative, float skyVisibility) {
    if (!he_UseWorld) return he_Ambient * skyVisibility;
    vec3 address = (relative + he_LightOrigin.xyz) * he_LightOrigin.w + 0.5;
    vec2 levels = he_LightOrigin.w == 0.0 ? he_LightOrigin.xy :
        textureLod(he_WorldLevels, address / vec3(textureSize(he_WorldLevels, 0)), 0.0).rg;
    vec2 uv = (levels * 15.0 + 0.5) / 16.0;
    vec3 total = pow(textureLod(he_Lightmap, uv, 0.0).rgb, vec3(2.2));
    if (skyVisibility == 1.0) return total;
    vec3 block = pow(textureLod(he_Lightmap, vec2(uv.x, 0.5 / 16.0), 0.0).rgb, vec3(2.2));
    return block + max(total - block, vec3(0.0)) * skyVisibility;
}

#if defined(HE_SELF_SHADOW) && !defined(HE_BAKED)
float he_Transmittance(vec3 pos, vec3 direction, vec3 metric, vec3 cell) {
    vec3 delta = (mat3(he_Local) * direction) * metric;
    float stepLength = he_ShadowStep(delta);
    float tau = 0.0, travel = 0.0;
    for (int i = 0; i < HE_SHADOW_STEPS; ++i) {
        vec3 probe = pos + direction * (travel + 0.5 * stepLength);
        HePoint point;
        float distanceToSurface = he_Distance(probe, point, he_Shell);
        float edge = he_Shell > 0.0 ? he_Shell - abs(distanceToSurface) : -distanceToSurface;
        if (edge > 0.0) {
            vec3 relative = he_ViewToWorld * probe;
            vec3 normal = he_Direction(transpose(mat3(he_Local)) * point.normal);
            float density, g;
            vec3 albedo, emission;
            sg_volume(point.local, point.generated, he_Eye + relative, relative, -(he_ViewToWorld * direction),
                      edge, abs(distanceToSurface), he_ViewToWorld * normal, point.uv, point.age,
                      point.along, point.tint, max(cell, abs(delta) * stepLength), density, albedo, g, emission);
            tau += density * point.tint.a * stepLength;
        }
        travel += stepLength;
        stepLength *= HE_SHADOW_GROWTH;
    }
    return exp(-tau);
}
#endif

vec4 he_Sample(vec3 pos, vec3 ray, float ds, HeLightReceiver footprint) {
    HePoint point;
    float pixel = max(length(footprint.dx), length(footprint.dy));
    float distanceToSurface = he_Distance(pos, point, he_Shell + 0.5 * (pixel + ds));
    float boundary = he_Shell > 0.0 ? he_Shell - abs(distanceToSurface) : -distanceToSurface;
    vec3 normal = he_Direction(transpose(mat3(he_Local)) * point.normal);
    float projected = length(vec2(dot(normal, footprint.dx), dot(normal, footprint.dy)));
    float filterWidth = max(1e-5, max(projected, ds * abs(dot(normal, ray))));
    if (boundary <= -0.5 * filterWidth || point.tint.a <= 0.0) return vec4(0.0);
    float halfWidth = 0.5 * filterWidth;
    float lo = distanceToSurface - halfWidth;
    if (he_Shell > 0.0) lo = max(lo, -he_Shell);
    float hi = min(distanceToSurface + halfWidth, he_Shell);
    float coverage = clamp((hi - lo) / filterWidth, 0.0, 1.0);
    float distanceSample = lo < 0.0 && hi > 0.0
        ? 0.5 * (lo * lo + hi * hi) / max(hi - lo, 1e-8)
        : abs(0.5 * (lo + hi));
    float edge = he_Shell > 0.0 ? he_Shell - distanceSample : distanceSample;
    vec3 relative = he_ViewToWorld * pos;
    mat3 toLocal = mat3(he_Local);
    vec3 metric = he_GeneratedScale();
    vec3 dx = toLocal * footprint.dx;
    vec3 dy = toLocal * footprint.dy;
    vec3 dz = toLocal * (ray * ds);
    if (he_Shape == HE_LIGHT && he_Parameters.y >= 0.0) {
        float axial = max(-point.local.z, 1e-6);
        vec2 slope = he_ConeSlope();
        dx.xy += point.local.xy * (dx.z / axial);
        dy.xy += point.local.xy * (dy.z / axial);
        dz.xy += point.local.xy * (dz.z / axial);
        metric = vec3(0.5 / max(slope * axial, vec2(1e-6)), 1.0 / he_Parameters.x);
    }
    vec3 cell = metric * sqrt(3.0 * (dx * dx + dy * dy) + dz * dz);
    float density, g;
    vec3 color, emission;
#ifdef HE_BAKED
    vec3 size = vec3(textureSize(he_Scattering, 0));
    vec3 texels = cell * size;
    float lod = log2(max(1.0, max(texels.x, max(texels.y, texels.z))));
    vec3 uvw = clamp(point.generated, vec3(0.0), vec3(1.0));
    if (lod <= 1.0) {
        ivec3 dims = textureSize(he_BakedLight, 0);
        ivec3 tile = min(ivec3(uvw * vec3(dims)), dims - 1);
        if (texelFetch(he_BakedLight, tile, 0).g == 0.0) return vec4(0.0);
    }
    vec4 medium = textureLod(he_Scattering, uvw, lod);
    vec4 glow = textureLod(he_Radiance, uvw, lod);
    density = medium.a;
    color = medium.rgb / max(density, 1e-8);
    emission = glow.rgb;
    g = clamp(glow.a / max(density, 1e-8), -0.99, 0.99);
#else
    sg_volume(point.local, point.generated, he_Eye + relative, relative, -(he_ViewToWorld * ray),
              max(edge, 0.0), distanceSample, he_ViewToWorld * normal, point.uv, point.age,
              point.along, point.tint, cell, density, color, g, emission);
#endif
    if (density <= 0.0 && all(lessThanEqual(emission, vec3(0.0)))) return vec4(0.0);
    vec3 source = emission;
    if (density > 0.0) {
        vec3 incident = he_Incident(pos, ray, footprint, g, ds);
        float skyVisibility = 1.0;
#ifdef HE_SELF_SHADOW
#ifdef HE_BAKED
        float visibility = textureLod(he_BakedLight, uvw, 0.0).r;
#else
        vec3 lightDir = he_Beam < 0 ? he_SkyDirection :
                        he_Direction(texelFetch(he_Lights, he_Beam * 3).xyz - pos);
        float visibility = he_Transmittance(pos, lightDir, metric, cell);
#endif
        if (he_Beam >= 0) incident *= visibility;
        else skyVisibility = mix(0.23, he_UseWorld ? 1.0 : 2.45, visibility);
#endif
        if (he_Beam < 0) incident += he_WorldFill(relative, skyVisibility);
        source += density * color * incident;
    }
    float thickness = ds * coverage * point.tint.a;
    vec4 result = vec4(source * point.tint.rgb, he_Beam >= 0 ? 0.0 : density) * thickness;
    if (any(isnan(result)) || any(isinf(result))) return vec4(0.0);
    return result;
}

vec2 he_BoxInterval(vec3 center, vec3 inv, vec3 extent) {
    vec3 a = (-extent - center) * inv;
    vec3 b = (extent - center) * inv;
    vec3 enter = min(a, b), exitAt = max(a, b);
    return vec2(max(enter.x, max(enter.y, enter.z)), min(exitAt.x, min(exitAt.y, exitAt.z)));
}

vec2 he_BoxSupport(vec3 pos, vec3 ray, float pixel, inout float anchor) {
    vec3 center = (he_Local * vec4(pos, 1.0)).xyz;
    vec3 direction = mat3(he_Local) * ray;
    vec3 inv = mix(vec3(-1.0), vec3(1.0), greaterThanEqual(direction, vec3(0.0))) /
               max(abs(direction), vec3(1e-10));
    vec3 units = 1.0 / max(he_AxisScale, vec3(1e-8));
    vec3 extent = 0.5 + he_Shell * units;
    vec2 hit = he_BoxInterval(center, inv, extent);
    if (hit.x < hit.y) anchor = hit.x;
    return he_BoxInterval(center, inv, extent + 0.5 * pixel * units);
}

float he_SamplePitch(vec3 ray) {
    if (he_Shell > 0.0) return 0.25 * he_Shell;
    if (he_Shape == HE_SEGMENT) return 0.25 * max(he_Parameters.x, he_Parameters.y);
    if (he_Shape == HE_LIGHT) return he_Beam >= 0 && he_Beam < he_GlobalLights.z ? 0.10 : 0.32;
    vec3 local = mat3(he_Local) * ray * he_GeneratedScale();
    return min(0.32, 1.0 / max(20.0 * length(local), 1e-6));
}

uniform uvec4 he_BlueRanks[16];
uniform vec4 he_JitterPhase;
uniform mat4 he_PreviousClip;

float he_Blue(ivec2 cell) {
    ivec2 p = cell & 15;
    uint word = he_BlueRanks[p.y][p.x >> 2];
    return (float((word >> (8 * (p.x & 3) + 4)) & 15u) + 0.5) / 16.0;
}

vec3 he_ProbeJitter(ivec2 cell, vec2 uv, vec3 point) {
    vec4 clip = he_PreviousClip * vec4(point, 1.0);
    if (clip.w <= 0.0 || any(greaterThan(abs(clip.xyz), vec3(clip.w)))) return vec3(0.0);
    vec2 shift = (clip.xy / clip.w * 0.5 + 0.5 - uv) * he_Viewport;
    float motion = smoothstep(0.01, 0.5, length(shift));
    vec3 rank = vec3(he_Blue(cell), he_Blue(ivec2(-cell.y, cell.x) + 5), he_Blue(cell + ivec2(3, 7)));
    return (fract(rank + he_JitterPhase.xyz) - 0.5) * vec3(0.08, 0.08, 0.12) * motion;
}

void main() {
    ivec2 column = ivec2(gl_FragCoord.xy) + he_Crop.xy;
    vec2 limits = he_TestDepth ? texelFetch(he_DepthLimit, column, 0).rg : vec2(round(1.0 / he_Z.z) - 2.0);
    float split = floor(limits.y);
    float index = float(he_Slice);
    float layer = index > split ? index - 1.0 : index;
    if (layer >= limits.x) discard;
    vec2 uv = (vec2(column) + 0.5) / he_Viewport;
    float front = he_SliceDepth(layer);
    float back = he_SliceDepth(layer + 1.0);
    float mid = 0.5 * (front + back);
    vec3 pos, ray, dx, dy;
    float ds;
    he_Cell(uv, mid, back - front, pos, ray, ds, dx, dy);
    vec3 jitter = he_JitterPhase.w > 0.0 && layer != split ? he_ProbeJitter(column, uv, pos) : vec3(0.0);
    HeLightReceiver footprint = HeLightReceiver(vec3(0.0), dx, dy, vec3(0.0));
    float pixel = max(length(footprint.dx), length(footprint.dy));
    if (he_Shape == HE_LIGHT) {
        vec3 unused;
        float edge = he_LightBoundary((he_Local * vec4(pos, 1.0)).xyz, unused);
        if (edge > he_Shell + 0.5 * (ds + pixel)) discard;
    }
    float begin = -0.5 * ds;
    float end = 0.5 * ds;
    bool beforeSurface = index <= split;
    float surface = (fract(limits.y) - 0.5) * ds;
    if (layer != split) {
        float distanceVS = mix(he_SliceDepth(split), he_SliceDepth(split + 1.0), fract(limits.y));
        surface = (distanceVS - mid) * (ds / (back - front));
    }
    if (beforeSurface) end = min(end, surface);
    else begin = max(begin, surface);
    if (end <= begin) discard;
    float anchor = dot(he_ToView[3].xyz - pos, ray);
    vec2 support = vec2(-1e30, 1e30);
    if (he_Shape == HE_BOX) {
        support = he_BoxSupport(pos, ray, pixel, anchor);
        begin = max(begin, support.x);
        end = min(end, support.y);
        if (end <= begin) discard;
    }
    float nearOffset = (he_SliceDepth(0.0) - mid) * (ds / (back - front));
    support.x = max(support.x, nearOffset);
    anchor = max(anchor, nearOffset);
    const int maxProbes = 24;
    float referencePixel = pixel;
    if (he_Z.w > 0.0) referencePixel *= max(0.0, mid + anchor) / mid;
    float interval = min(ds, support.y - support.x);
    float spacing = max(max(he_SamplePitch(ray), referencePixel * 0.5), interval / float(maxProbes - 1));
    float stepIndex = (begin - anchor) / spacing;
    float first = begin - fract(stepIndex) * spacing;
    int startIndex = int(floor(stepIndex));
    float depthSlope = he_Z.w > 0.0 ? ds / (mid + he_Z.w) : 0.0;
    vec4 result = vec4(0.0);
    float lockWeight = smoothstep(0.5 * spacing, spacing, ds);
    for (int j = 0; j < maxProbes; ++j) {
        float a = first + float(j) * spacing;
        if (a >= end) break;
        float covered = lockWeight == 0.0 ? end - begin : min(end, a + spacing) - max(begin, a);
        if (covered <= 0.0) continue;
        float lo = max(support.x, mix(begin, a, lockWeight));
        float hi = min(support.y, mix(end, a + spacing, lockWeight));
        if (beforeSurface) hi = min(hi, surface);
        else lo = max(lo, surface);
        float span = hi - lo;
        if (span <= 0.0) continue;
        float center = 0.5 * (lo + hi);
        float pitch = ds + center * depthSlope;
        float spread = 0.5 * smoothstep(1.0, 3.0, pitch / spacing);
        float scale = he_Z.w > 0.0 ? (mid + center) / mid : 1.0;
        float ratio = min(1.0, pixel * scale / spacing);
        float offset = center + jitter.z * span * ratio;
        footprint.dx = dx * scale;
        footprint.dy = dy * scale;
        footprint.dz = ray * span;
        int stratum = (startIndex + j) & 3;
        vec2 shift = vec2((stratum & 1) == 0 ? -1.0 : 1.0, stratum == 0 || stratum == 3 ? -1.0 : 1.0);
        vec2 lateral = (shift * spread + jitter.xy) * ratio;
        vec3 across = lateral.x * footprint.dx + lateral.y * footprint.dy;
        result += he_Sample(pos + ray * offset + across, ray, span, footprint) * (covered / span);
        if (lockWeight == 0.0) break;
    }
    he_Medium = clamp(result, vec4(0.0), vec4(65504.0));
    float strength = max(max(he_Medium.r, he_Medium.g), max(he_Medium.b, he_Medium.a));
    if (strength <= 0.0) discard;
    gl_FragDepth = 1.0 / (1.0 + strength);
}
