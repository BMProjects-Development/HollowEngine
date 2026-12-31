layout(triangles) in;
layout(triangle_strip, max_vertices=3) out;
flat in int level[];
flat out int slice;

void main() {
    for (int i = 0; i < 3; ++i) {
        gl_Layer = level[0];
        slice = level[0];
        gl_Position = gl_in[i].gl_Position;
        EmitVertex();
    }
    EndPrimitive();
}
