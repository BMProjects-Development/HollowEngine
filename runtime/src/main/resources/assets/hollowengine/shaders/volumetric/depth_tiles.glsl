#version 330 core
uniform sampler2D he_SceneDepth;
uniform ivec2 he_GridSize;
out vec2 depths;

float centerDepth(ivec2 pixel, ivec2 size) {
    ivec2 numerator = (2 * pixel + 1) * size;
    ivec2 divisor = 2 * he_GridSize;
    ivec2 nearest = numerator / divisor;
    vec2 delta = vec2(numerator - nearest * divisor) / vec2(divisor) - 0.5;
    float depth = texelFetch(he_SceneDepth, nearest, 0).r;
    if (depth >= 1.0) return depth;

    vec2 gradient = vec2(0.0);
    for (int axis = 0; axis < 2; ++axis) {
        if (delta[axis] == 0.0 || size[axis] < 3) continue;
        ivec2 stepAxis = axis == 0 ? ivec2(1, 0) : ivec2(0, 1);
        int shift = clamp(nearest[axis], 1, size[axis] - 2) - nearest[axis];
        ivec2 q = nearest + shift * stepAxis;
        float low = texelFetch(he_SceneDepth, q - stepAxis, 0).r;
        float middle = shift == 0 ? depth : texelFetch(he_SceneDepth, q, 0).r;
        float high = texelFetch(he_SceneDepth, q + stepAxis, 0).r;
        float left = middle - low;
        float right = high - middle;
        if (max(max(low, high), middle) >= 1.0 || abs(left - right) > min(abs(left), abs(right))) return depth;
        gradient[axis] = 0.5 * (high - low);
    }
    return depth + dot(delta, gradient);
}

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    ivec2 size = textureSize(he_SceneDepth, 0);
    ivec2 lo = pixel * size / he_GridSize;
    ivec2 hi = ((pixel + 1) * size + he_GridSize - 1) / he_GridSize;
    float depth = 0.0;
    for (int y = lo.y; y < hi.y; ++y) {
        for (int x = lo.x; x < hi.x; ++x) {
            depth = max(depth, texelFetch(he_SceneDepth, ivec2(x, y), 0).r);
        }
    }
    depths = vec2(depth, clamp(centerDepth(pixel, size), 0.0, depth));
}
