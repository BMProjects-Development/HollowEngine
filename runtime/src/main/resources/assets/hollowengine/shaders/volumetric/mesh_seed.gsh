layout(triangles) in;
layout(triangle_strip, max_vertices = VERTICES_PER_BATCH) out;
flat in int batch[];
flat in int face[];
flat out int slice;
flat out int triangle;
uniform float padding;

void corner(vec2 xy, int z) {
    slice = z;
    gl_Layer = z;
    triangle = face[0];
    gl_Position = vec4(xy, 0.0, 1.0);
    EmitVertex();
}

void main() {
    vec3 a = gl_in[0].gl_Position.xyz, b = gl_in[1].gl_Position.xyz, c = gl_in[2].gl_Position.xyz;
    vec3 size = voxelStep();
    if (any(lessThanEqual(size, vec3(0.0)))) return;
    vec3 margin = vec3(padding + length(size));
    vec3 low = (min(a, min(b, c)) - margin - lowerBound()) / size;
    vec3 high = (max(a, max(b, c)) + margin - lowerBound()) / size;
    int first = max(0, int(floor(low.z))) + batch[0] * LAYERS_PER_BATCH;
    int last = min(first + LAYERS_PER_BATCH, min(grid.z, int(ceil(high.z))));
    vec2 lo = 2.0 * low.xy / vec2(grid.xy) - 1.0;
    vec2 hi = 2.0 * high.xy / vec2(grid.xy) - 1.0;
    for (int z = first; z < last; ++z) {
        corner(lo, z);
        corner(vec2(hi.x, lo.y), z);
        corner(vec2(lo.x, hi.y), z);
        corner(hi, z);
        EndPrimitive();
    }
}
