layout(location=0) in vec3 position;
layout(location=2) in vec2 uv;
layout(location=5) in vec3 normal;
uniform bool hasUV;
out vec4 positionU;
out vec4 normalV;

void main() {
    vec2 localUV = hasUV ? uv : vec2(0.0);
    vec3 displaced = position;
#ifdef HE_VERTEX_OFFSET
    vec3 view = (modelView * vec4(position, 1.0)).xyz;
    vec3 offset = he_MaterialOffset(localUV, tint, view, normalize(normalMatrix * normal), position, Sampler0);
    displaced += inverse(mat3(modelView)) * offset;
#endif
    positionU = vec4(displaced, localUV.x);
    normalV = vec4(normal, localUV.y);
}
