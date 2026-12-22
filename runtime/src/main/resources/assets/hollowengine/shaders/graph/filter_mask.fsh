#version 150

uniform sampler2D Source;
uniform sampler2D Filtered;
uniform sampler2D Weight;
uniform vec4 SourceRect;
uniform vec2 LogicalSize;
uniform vec4 MaskParams; // mode, angle, stop count, invert
uniform vec4 Channel;
uniform vec2 Limits;
uniform float SourceOpaque;

in vec2 texCoord;
out vec4 fragColor;

float sg_gradient_position(vec2 uv, float degrees, vec2 size) {
    float angle = radians(degrees - 90.0);
    vec2 axis = vec2(cos(angle), sin(angle)) * size;
    return clamp(0.5 + dot(uv - 0.5, axis) / max(abs(axis.x) + abs(axis.y), 0.00001), 0.0, 1.0);
}

float sg_profile(sampler2D profile, float count, float t) {
    if (count < 0.0) return t;
    int n = clamp(int(count), 0, textureSize(profile, 0).x);
    if (n == 0) return 1.0;
    int lo = 0;
    int hi = n;
    while (lo < hi) {
        int mid = (lo + hi) / 2;
        if (texelFetch(profile, ivec2(mid, 0), 0).r <= t) lo = mid + 1;
        else hi = mid;
    }
    vec2 a = texelFetch(profile, ivec2(max(0, lo - 1), 0), 0).rg;
    if (lo == 0 || lo == n) return a.y;
    vec2 b = texelFetch(profile, ivec2(lo, 0), 0).rg;
    return mix(a.y, b.y, (t - a.x) / (b.x - a.x));
}

void main() {
    vec4 before = texture(Source, texCoord);
    if (SourceOpaque > 0.5) before.a = 1.0;
    vec2 uv = (vec2(texCoord.x, 1.0 - texCoord.y) - SourceRect.xy) / SourceRect.zw;
    float weight = before.a;
    if (MaskParams.x > 1.5) {
        float t = MaskParams.x > 2.5 ? length((uv - 0.5) * 2.0)
            : sg_gradient_position(uv, MaskParams.y, LogicalSize);
        weight = sg_profile(Weight, MaskParams.z, t);
    } else if (MaskParams.x > 0.5) {
        vec2 edge = 0.5 / vec2(textureSize(Weight, 0));
        weight = dot(texture(Weight, clamp(uv, edge, 1.0 - edge)), Channel);
    }
    weight = Limits.x == Limits.y ? step(Limits.x, weight)
        : clamp((weight - Limits.x) / (Limits.y - Limits.x), 0.0, 1.0);
    if (MaskParams.w > 0.5) weight = 1.0 - weight;
    fragColor = mix(before, texture(Filtered, texCoord), weight);
}
