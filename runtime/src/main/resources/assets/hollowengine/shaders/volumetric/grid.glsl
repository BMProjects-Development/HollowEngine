uniform vec4 he_Z;
uniform mat4 he_RayMatrix;
uniform vec2 he_Viewport;
uniform ivec3 he_Crop;

float he_SliceDepth(float layer) {
    float q = he_Z.x + layer * he_Z.y;
    return he_Z.w > 0.0 ? he_Z.w * (exp(q) - 1.0) : q;
}

void he_Cell(vec2 uv, float mid, float span, out vec3 pos, out vec3 ray,
             out float lengthVS, out vec3 dx, out vec3 dy) {
    vec2 ndc = uv * 2.0 - 1.0;
    dx = he_RayMatrix[0].xyz * (2.0 / he_Viewport.x);
    dy = he_RayMatrix[1].xyz * (2.0 / he_Viewport.y);
    if (he_Z.w > 0.0) {
        vec3 direction = mat3(he_RayMatrix) * vec3(ndc, 1.0);
        float inv = inversesqrt(dot(direction, direction));
        ray = direction * inv;
        pos = he_RayMatrix[3].xyz + mid * ray;
        lengthVS = span;
        dx = (dx - ray * dot(ray, dx)) * (mid * inv);
        dy = (dy - ray * dot(ray, dy)) * (mid * inv);
    } else {
        vec3 direction = he_RayMatrix[2].xyz;
        pos = (he_RayMatrix * vec4(ndc, mid, 1.0)).xyz;
        ray = normalize(direction);
        lengthVS = span * length(direction);
    }
}
