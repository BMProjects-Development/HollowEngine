#version 330 core
uniform sampler2D he_Tiles;
uniform vec4 he_FogDepth;
uniform mat4 he_FogUnproject;
out vec2 limits;
float he_VolumeLayer(vec2 uv, float depth);

void main() {
    ivec2 tile = ivec2(gl_FragCoord.xy);
    ivec2 size = textureSize(he_Tiles, 0);
    float depth = 0.0;
    float nearest = 1.0;
    for (int y = -1; y <= 1; ++y) {
        for (int x = -1; x <= 1; ++x) {
            ivec2 p = clamp(tile + ivec2(x, y), ivec2(0), size - 1);
            vec2 range = texelFetch(he_Tiles, p, 0).rg;
            depth = max(depth, range.r);
            nearest = min(nearest, range.g);
        }
    }
    vec2 ndc = gl_FragCoord.xy * (2.0 / vec2(size)) - 1.0;
    vec4 point = he_FogUnproject * vec4(ndc, depth * 2.0 - 1.0, 1.0);
    float coordinate;
    if (he_FogDepth.w > 0.0) {
        vec3 eye = he_FogUnproject[2].xyz / he_FogUnproject[2].w;
        vec4 dx = he_FogUnproject[0] * (3.0 / float(size.x));
        vec4 dy = he_FogUnproject[1] * (3.0 / float(size.y));
        vec3 reach = abs(point.xyz - eye * point.w)
                   + abs(dx.xyz - eye * dx.w) + abs(dy.xyz - eye * dy.w);
        float minW = point.w - abs(dx.w) - abs(dy.w);
        coordinate = log(1.0 + length(reach) / (max(minW, 1e-8) * he_FogDepth.w));
    } else {
        coordinate = -point.z / point.w;
    }
    float count = round(1.0 / he_FogDepth.z) - 2.0;
    limits.r = depth >= 1.0 ? count : (coordinate - he_FogDepth.x) / he_FogDepth.y;

    limits.g = nearest >= 1.0 ? count : clamp(he_VolumeLayer(ndc * 0.5 + 0.5, nearest), 0.0, count);
}
