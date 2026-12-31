#version 150

uniform sampler2D Sampler0;
uniform sampler2D Original;
uniform sampler2D PanelDepth;
uniform float ReplaceBackdrop;
uniform float ProjectWorld;
uniform mat4 PanelToScreen;
uniform vec4 ColorModulator;
uniform vec2 TexelSize;
uniform vec4 SampleRect;
uniform vec4 MaskRect;
uniform float MaskRadius;
uniform float MaskSoftness;
uniform float OpaqueSource;
uniform float AlphaMask;
uniform float PremultipliedSource;
uniform float StraightOutput;

in vec2 texCoord0;
in vec4 vertexColor;

out vec4 fragColor;

vec2 clampSampleUv(vec2 uv) {
    vec2 minUv = SampleRect.xy + TexelSize * 0.5;
    vec2 maxUv = SampleRect.xy + SampleRect.zw - TexelSize * 0.5;
    return clamp(uv, minUv, maxUv);
}

float roundedMask(vec2 uv) {
    if (MaskRadius <= 0.001) {
        return 1.0;
    }

    vec2 texSize = 1.0 / TexelSize;
    vec2 point = (uv - MaskRect.xy) * texSize;
    vec2 size = MaskRect.zw * texSize;
    vec2 halfSize = size * 0.5;
    float clampedRadius = min(MaskRadius, min(halfSize.x, halfSize.y));
    vec2 q = abs(point - halfSize) - (halfSize - vec2(clampedRadius));
    float distanceToEdge = length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - clampedRadius;
    return 1.0 - smoothstep(0.0, max(MaskSoftness, 0.001), distanceToEdge);
}

vec4 samplePremultiplied(vec2 uv) {
    vec4 color = texture(Sampler0, clampSampleUv(uv));
    if (OpaqueSource > 0.5) {
        return vec4(color.rgb, 1.0);
    }
    if (PremultipliedSource < 0.5) color.rgb *= color.a;
    return color;
}

void main() {
    // Keep emitted light independent of coverage, including through masks and blur.
    if (ProjectWorld > 0.5) {
        vec4 p = PanelToScreen * vec4(texCoord0, 0.0, 1.0);
        if (p.w <= 0.0) discard;
        vec2 uv = p.xy / p.w;
        vec2 screen = vec2(uv.x, 1.0 - uv.y);
        if (any(lessThan(screen, vec2(0.0))) || any(greaterThan(screen, vec2(1.0)))) discard;
        ivec2 size = textureSize(PanelDepth, 0);
        ivec2 pixel = min(ivec2(screen * vec2(size)), size - 1);
        if (p.z / p.w * 0.5 + 0.5 > texelFetch(PanelDepth, pixel, 0).r) discard;
        fragColor = vec4(texelFetch(Sampler0, pixel, 0).rgb, 1.0);
        return;
    }
    vec4 color = samplePremultiplied(texCoord0);
    vec4 tint = vertexColor * ColorModulator;
    color.rgb = (AlphaMask > 0.5 ? vec3(color.a) : color.rgb) * tint.rgb;
    float amount = tint.a * roundedMask(texCoord0);
    if (ReplaceBackdrop > 0.5) {
        if (amount <= 0.0) discard;
        fragColor = amount < 1.0 ? mix(texture(Original, texCoord0), color, amount) : color;
        return;
    }
    color *= amount;
    if (StraightOutput > 0.5) {
        // A straight RGBA image needs enough coverage to encode any excess light.
        color.a = max(color.a, max(color.r, max(color.g, color.b)));
        if (color.a > 0.0) color.rgb /= color.a;
    }
    fragColor = color;
}
