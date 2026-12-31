in vec3 bound;
out vec4 result;

void main() {
    if (any(isnan(bound)) || any(isinf(bound))) discard;
    result = vec4(bound, 1.0);
}
