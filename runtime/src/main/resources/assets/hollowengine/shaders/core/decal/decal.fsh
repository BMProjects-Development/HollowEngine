#version 150

uniform sampler2D Sampler0;
uniform sampler2D Sampler2;
uniform sampler2D SceneDepth;

uniform mat4 InvViewProjMat;
uniform mat4 DecalInverse;
uniform vec3 DecalUp;
uniform vec4 DecalColor;
uniform float AngleCos;
uniform vec2 LightUV;
uniform vec4 Viewport;
uniform vec4 UvRect;

uniform sampler2D Emission;
uniform vec2 Outputs;

uniform float Overlay;
uniform vec4 OverlayColor;

out vec4 fragColor;

vec3 pointAt(vec2 pixel, float depth) {
    vec2 screen = pixel / Viewport.zw;
    vec4 point = InvViewProjMat * vec4(screen * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
    return point.xyz / point.w;
}

vec3 surfaceAt(vec2 pixel) {
    return pointAt(pixel, texture(SceneDepth, pixel / Viewport.zw).r);
}

vec2 pictureAt(vec3 cube) {
    return vec2(cube.x * 0.5 + 0.5, 0.5 - cube.y * 0.5);
}

// Clamp both trilinear samples to complete texels of the selected flipbook cell.
vec2 cellUv(vec2 uv, vec2 dx, vec2 dy, out float lod) {
    vec2 size = vec2(textureSize(Sampler0, 0));
    vec2 start = round(clamp(UvRect.xy, 0.0, 1.0) * size);
    vec2 end = round(clamp(UvRect.xy + UvRect.zw, 0.0, 1.0) * size);
    vec2 span = end - start;
    float side = min(abs(span.x), abs(span.y));
    if (side < 1.0) discard;
    dx *= span;
    dy *= span;
    lod = min(floor(log2(side)), 0.5 * log2(max(1.0, max(dot(dx, dx), dot(dy, dy)))));
    vec2 low = min(start, end) / size;
    vec2 high = max(start, end) / size;
    vec2 level = vec2(textureSize(Sampler0, int(ceil(lod))));
    if (any(lessThan(floor(high * level) - ceil(low * level), vec2(1.0)))) {
        lod = max(0.0, ceil(lod) - 1.0);
        level = vec2(textureSize(Sampler0, int(lod)));
    }
    return clamp((start + span * uv) / size, (ceil(low * level) + 0.5) / level, (floor(high * level) - 0.5) / level);
}

void main() {
    vec2 pixel = gl_FragCoord.xy - Viewport.xy;
    float depth = texture(SceneDepth, pixel / Viewport.zw).r;
    if (depth >= 1.0) discard;
    vec3 surface = pointAt(pixel, depth);
    vec3 cube = (DecalInverse * vec4(surface, 1.0)).xyz;
    if (any(greaterThan(abs(cube), vec3(1.0)))) discard;

    vec3 right = surfaceAt(pixel + vec2(1.0, 0.0)) - surface;
    vec3 left = surface - surfaceAt(pixel - vec2(1.0, 0.0));
    vec3 up = surfaceAt(pixel + vec2(0.0, 1.0)) - surface;
    vec3 down = surface - surfaceAt(pixel - vec2(0.0, 1.0));
    vec3 across = dot(right, right) < dot(left, left) ? right : left;
    vec3 along = dot(up, up) < dot(down, down) ? up : down;

    if (AngleCos > -1.0) {
        vec3 normal = normalize(cross(across, along));
        if (dot(normal, surface - pointAt(pixel, 0.0)) > 0.0) normal = -normal;
        if (dot(normal, DecalUp) + 1e-6 < AngleCos) discard;
    }

    vec2 uv = pictureAt(cube);
    if (Overlay > 0.5) {
        float edge = min(min(uv.x, 1.0 - uv.x), min(uv.y, 1.0 - uv.y));
        float border = 1.0 - smoothstep(0.0, 0.025, edge);
        float top = uv.y < 0.1 ? 0.6 : 0.0;
        fragColor = vec4(OverlayColor.rgb, OverlayColor.a * (0.45 + 0.55 * max(border, top)));
        return;
    }
    vec2 uvAcross = (mat3(DecalInverse) * across).xy * vec2(0.5, -0.5);
    vec2 uvAlong = (mat3(DecalInverse) * along).xy * vec2(0.5, -0.5);
    float lod;
    uv = cellUv(uv, uvAcross, uvAlong, lod);
    vec4 color = textureLod(Sampler0, uv, lod);
    color.a *= DecalColor.a;
    if (color.a <= 0.0) discard;
    color.rgb *= Outputs.x;
    if (LightUV.x >= 0.0) color.rgb *= texture(Sampler2, clamp(LightUV / 256.0, vec2(0.5 / 16.0), vec2(15.5 / 16.0))).rgb;
    if (Outputs.y > 0.5) {
        vec3 emission = textureLod(Emission, uv, lod).rgb;
        color.rgb = pow(max(pow(color.rgb, vec3(2.2)) + emission, vec3(0.0)), vec3(1.0 / 2.2));
    }
    fragColor = vec4(color.rgb * DecalColor.rgb, color.a);
}
