#version 330 core

#import <sodium:include/chunk_vertex.glsl>

uniform mat4 he_DepthMatrix;
uniform vec3 u_RegionOffset;
uniform vec2 u_TexCoordShrink;
out vec2 he_BlockUV;

void main() {
    _vert_init();
    uvec3 section = (uvec3(_draw_id) >> uvec3(5u, 0u, 2u)) & uvec3(7u, 3u, 7u);
    vec3 position = _vert_position + vec3(section) * 16.0 + u_RegionOffset;
    gl_Position = he_DepthMatrix * vec4(position, 1.0);
    he_BlockUV = _vert_tex_diffuse_coord + _vert_tex_diffuse_coord_bias * u_TexCoordShrink;
}
