layout(location=0) in vec3 position;
out float layer;

void main() {
    vec3 cell = (position - lowerBound()) / voxelStep();
    layer = cell.z;
    gl_Position = vec4(2.0 * cell.xy / vec2(grid.xy) - 1.0, 0.0, 1.0);
}
