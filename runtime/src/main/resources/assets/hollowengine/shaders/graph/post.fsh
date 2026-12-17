#version 150

uniform sampler2D Source;
uniform vec2 SourceSize;
uniform vec2 LogicalSize;
uniform vec4 SourceRect;
uniform float SourceOpaque;
uniform float Premultiplied;
uniform float ShaderTime;
uniform float PlayerHealth;
#define Sampler0 Source
//#uniforms

in vec2 texCoord;
out vec4 fragColor;

vec4 sg_source(vec2 uv) {
    vec2 p = SourceRect.xy + uv * SourceRect.zw;
    vec2 edge = 0.5 / vec2(textureSize(Source, 0));
    vec4 c = texture(Source, clamp(vec2(p.x, 1.0 - p.y), edge, 1.0 - edge));
    if (SourceOpaque > 0.5) return vec4(c.rgb, 1.0);
    if (Premultiplied > 0.5) c.a = max(c.a, max(c.r, max(c.g, c.b)));
    if (c.a <= 0.0) return vec4(0.0);
    return Premultiplied > 0.5 ? vec4(c.rgb / c.a, c.a) : c;
}

vec2 sg_frame_uv(vec2 uv) {
    return uv;
}

//#view
//#functions

void main() {
    vec2 sg_uv = (vec2(texCoord.x, 1.0 - texCoord.y) - SourceRect.xy) / SourceRect.zw;
    vec2 sg_texture_uv = sg_uv;
    float sg_time = ShaderTime;
    //#coordinates
    vec3 sg_out_color;
    float sg_out_alpha;
    //#fragment

    float a = clamp(sg_out_alpha, 0.0, 1.0);
    fragColor = a <= 0.0 ? vec4(0.0) : vec4(sg_out_color * (Premultiplied > 0.5 ? a : 1.0), a);
}
