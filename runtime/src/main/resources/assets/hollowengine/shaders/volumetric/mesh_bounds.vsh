layout(location=0) in vec3 position;
uniform float padding;
out vec3 bound;

void main() {
    float side = gl_InstanceID == 0 ? -1.0 : 1.0;
    gl_Position = vec4(side * 0.5, 0.0, 0.0, 1.0);
    gl_PointSize = 1.0;
    bound = position * side + padding;
}
