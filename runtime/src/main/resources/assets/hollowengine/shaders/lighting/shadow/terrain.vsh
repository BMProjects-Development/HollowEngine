#version 150

in vec3 Position;
in vec2 UV0;

uniform mat4 he_DepthMatrix;
uniform vec3 u_RegionOffset;
out vec2 he_BlockUV;

void main() {
    gl_Position = he_DepthMatrix * vec4(Position + u_RegionOffset, 1.0);
    he_BlockUV = UV0;
}
