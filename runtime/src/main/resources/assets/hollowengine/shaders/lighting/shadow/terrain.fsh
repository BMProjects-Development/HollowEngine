#version 150

uniform sampler2D he_BlockAtlas;
uniform int he_Cutout;
in vec2 he_BlockUV;

void main() {
    if (he_Cutout != 0 && texture(he_BlockAtlas, he_BlockUV).a < 0.1) discard;
}
