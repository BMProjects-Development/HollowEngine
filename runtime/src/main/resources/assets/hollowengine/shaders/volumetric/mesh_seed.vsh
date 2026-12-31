layout(location=0) in vec3 position;
flat out int batch;
flat out int face;

void main() {
    batch = gl_InstanceID;
    face = gl_VertexID / 3;
    gl_Position = vec4(position, 1.0);
}
