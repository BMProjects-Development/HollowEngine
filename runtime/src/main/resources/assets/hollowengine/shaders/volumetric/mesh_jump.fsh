flat in int slice;
uniform sampler2DArray seeds;
uniform usampler2D parity;
uniform int jump;
out vec4 result;

void main() {
    ivec3 cell = ivec3(gl_FragCoord.xy, slice);
    vec3 p = voxelCenter(cell);
    vec4 nearest = texelFetch(seeds, cell, 0);
    vec3 delta = nearest.xyz - p;
    float best = nearest.w != 0.0 ? dot(delta, delta) : 1e35;
    vec3 width = voxelStep();
    if (best > dot(width, width)) {
        for (int z = -1; z <= 1; ++z) for (int y = -1; y <= 1; ++y) for (int x = -1; x <= 1; ++x) {
            ivec3 index = cell + ivec3(x, y, z) * jump;
            if (any(lessThan(index, ivec3(0))) || any(greaterThanEqual(index, grid))) continue;
            vec4 candidate = texelFetch(seeds, index, 0);
            vec3 diff = candidate.xyz - p;
            float dist = dot(diff, diff);
            if (candidate.w != 0.0 && dist < best) {
                best = dist;
                nearest = candidate;
            }
        }
    }
    if (jump == 1) {
        uvec4 column = texelFetch(parity, cell.xy, 0);
        bool closed = (column.w >> 31u) == 0u;
        uint word = column[slice / 32];
        if (closed && ((word >> uint(slice & 31)) & 1u) != 0u) nearest.w = -nearest.w;
    }
    result = nearest;
}
