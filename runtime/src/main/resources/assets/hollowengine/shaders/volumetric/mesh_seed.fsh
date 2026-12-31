flat in int slice;
flat in int triangle;
uniform samplerBuffer vertices;
uniform float padding;
out vec4 result;

void main() {
    int first = triangle * 6;
    vec3 a = texelFetch(vertices, first).xyz;
    vec3 b = texelFetch(vertices, first + 2).xyz;
    vec3 c = texelFetch(vertices, first + 4).xyz;
    vec3 p = voxelCenter(ivec3(gl_FragCoord.xy, slice));
    vec3 bary = heMeshWeights(p, a, b, c);
    vec3 closest = a * bary.x + b * bary.y + c * bary.z;
    float d = distance(p, closest);
    float radius = padding + length(voxelStep());
    if (!(d < radius)) discard;
    gl_FragDepth = d / radius;
    result = vec4(closest, float(triangle + 1));
}
