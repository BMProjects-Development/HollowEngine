uniform sampler3D he_Current;
uniform sampler3D he_Previous;
uniform sampler2D he_DepthLimit;
uniform bool he_TestDepth;
uniform bool he_Reuse;
uniform mat4 he_ToPrevious;
uniform mat4 he_PreviousProjection;
uniform vec4 he_PreviousZ;
uniform vec3 he_PreviousEye;
uniform vec3 he_Origin;
uniform vec3 he_Size;
flat in int he_Slice;
layout(location = 0) out vec4 he_Result;

vec4 he_HistoryPlane(ivec2 lo, ivec2 hi, int z, vec4 weights, out float valid) {
    vec4 a = texelFetch(he_Previous, ivec3(lo, z), 0);
    vec4 b = texelFetch(he_Previous, ivec3(hi.x, lo.y, z), 0);
    vec4 c = texelFetch(he_Previous, ivec3(lo.x, hi.y, z), 0);
    vec4 d = texelFetch(he_Previous, ivec3(hi, z), 0);
    weights *= step(vec4(0.0), vec4(a.a, b.a, c.a, d.a));
    valid = dot(weights, vec4(1.0));
    return a * weights.x + b * weights.y + c * weights.z + d * weights.w;
}

const float he_LayerEpsilon = 1e-4;

float he_HistorySample(vec3 address, int slice, out vec4 previous, out vec2 variance) {
    vec3 p = clamp(address - 0.5, vec3(0.0), he_Size - 1.0);
    ivec2 lo = ivec2(p.xy);
    ivec2 hi = min(lo + 1, ivec2(he_Size.xy) - 1);
    vec2 f = fract(p.xy);
    vec2 g = 1.0 - f;
    variance = f * g;
    vec4 weights = vec4(g.x, f.x, g.x, f.x) * vec4(g.yy, f.yy);
    int z = int(round(p.z));
    float dz = p.z - float(z);
    float valid;
    vec4 sum = he_HistoryPlane(lo, hi, z, weights, valid);
    if (abs(dz) > he_LayerEpsilon) {
        float otherValid;
        vec4 other = he_HistoryPlane(lo, hi, z + int(sign(dz)), weights, otherValid);
        if (he_Z.w > 0.0) other *= exp(-sign(dz) * he_PreviousZ.y);
        sum = mix(sum, other, abs(dz));
        valid = mix(valid, otherValid, abs(dz));
    }
    if (valid <= 0.0) return 0.0;
    float ratio = he_Z.y / he_PreviousZ.y;
    if (he_Z.w > 0.0) {
        float oldFront = he_PreviousZ.x + (he_Origin.z + float(z)) * he_PreviousZ.y;
        float oldSpan = (exp(he_PreviousZ.y) - 1.0) * he_PreviousZ.w * exp(oldFront);
        float span = he_SliceDepth(float(slice + 1)) - he_SliceDepth(float(slice));
        ratio = span / max(oldSpan, 1e-6);
    }
    previous = sum * (ratio / valid);
    return valid;
}

float he_Reproject(ivec3 cell, out vec4 previous, out float motion, out vec2 variance) {
    vec2 uv = (vec2(cell.xy) + 0.5) / he_Viewport;
    vec3 pos, ray, dx, dy;
    float center = float(cell.z) + 0.5;
    float distanceVS = he_SliceDepth(center);
    float pitch;
    he_Cell(uv, distanceVS, he_Z.y, pos, ray, pitch, dx, dy);
    vec3 old = (he_ToPrevious * vec4(pos, 1.0)).xyz;
    vec4 clip = he_PreviousProjection * vec4(old, 1.0);
    if (clip.w <= 0.0 || any(greaterThan(abs(clip.xyz), vec3(clip.w)))) return 0.0;
    float depth = he_PreviousZ.w > 0.0 ? log(1.0 + length(old - he_PreviousEye) / he_PreviousZ.w) : -old.z;
    float layer = (depth - he_PreviousZ.x) / he_PreviousZ.y;
    vec3 address = vec3((clip.xy / clip.w * 0.5 + 0.5) * he_Viewport, layer) - he_Origin;
    if (any(lessThan(address, vec3(0.0))) || any(greaterThanEqual(address, he_Size))) return 0.0;
    motion = length(address + he_Origin - (vec3(cell) + 0.5));
    if (motion < 0.001 && all(equal(he_Z.xy, he_PreviousZ.xy))) {
        variance = vec2(0.0);
        previous = texelFetch(he_Previous, ivec3(address), 0);
        return previous.a >= 0.0 ? 1.0 : 0.0;
    }
    float valid = he_HistorySample(address, cell.z, previous, variance);
    float travel = abs(layer - center);
    if (travel <= he_LayerEpsilon) return valid;

    if (he_Z.w > 0.0) pitch *= distanceVS + he_Z.w;
    float width2 = 0.5 * (dot(dx, dx) + dot(dy, dy));
    return valid * (width2 / (width2 + travel * pitch * pitch));
}

vec4 he_Coefficients(ivec3 cell) {
    int split = -1;
    if (he_TestDepth) {
        vec2 limits = texelFetch(he_DepthLimit, cell.xy, 0).rg;
        if (float(cell.z) >= limits.x) return vec4(0.0, 0.0, 0.0, -1.0);
        split = int(limits.y);
        if (cell.z > split) ++cell.z;
    }
    vec4 value = texelFetch(he_Current, cell, 0);
    if (cell.z == split) value += texelFetch(he_Current, cell + ivec3(0, 0, 1), 0);
    return min(value, vec4(65504.0));
}

void main() {
    ivec3 cell = ivec3(ivec2(gl_FragCoord.xy) + he_Crop.xy, he_Slice);
    vec4 current = he_Coefficients(cell);
    he_Result = current;
    if (current.a < 0.0 || !he_Reuse) return;
    vec4 previous;
    float motion;
    vec2 variance;
    float confidence = he_Reproject(cell, previous, motion, variance);
    if (confidence <= 0.0) return;
    if (all(equal(max(previous, current), vec4(0.0)))) return;

    vec4 low = current, high = current;
    vec4 correction = vec4(0.0);
    for (int axis = 0; axis < 2; ++axis) {
        ivec3 offset = axis == 0 ? ivec3(1, 0, 0) : ivec3(0, 1, 0);
        ivec3 left = cell - offset, right = cell + offset;
        vec4 a = left[axis] >= 0 ? he_Coefficients(left) : vec4(-1.0);
        vec4 b = right[axis] < int(he_Viewport[axis]) ? he_Coefficients(right) : vec4(-1.0);
        if (a.a >= 0.0 && b.a >= 0.0) correction += variance[axis] * (2.0 * current - a - b);
        if (a.a < 0.0) a = current;
        if (b.a < 0.0) b = current;
        low = min(low, min(a, b));
        high = max(high, max(a, b));
    }
    previous += 0.25 * confidence * correction;
    vec4 bounded = clamp(previous, low, high);
    vec4 delta = abs(previous - bounded) / max(max(current, previous), vec4(1e-5));
    float change = max(max(delta.x, delta.y), max(delta.z, delta.w));
    float moving = smoothstep(0.001, 0.08, motion);
    float weight = mix(0.42, 0.9, moving) * (1.0 - smoothstep(0.1, 0.85, change));
    he_Result = mix(current, bounded, weight * confidence);
}
