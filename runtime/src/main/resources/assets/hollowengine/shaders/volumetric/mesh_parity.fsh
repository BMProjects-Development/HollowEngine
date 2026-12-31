in float layer;
out uvec4 crossings;

void main() {
    int first = int(floor(layer + 0.5));
    ivec4 skip = clamp(first - ivec4(0, 32, 64, 96), 0, 32);
    crossings = (uvec4(0xffffffffu) << uvec4(skip & 31)) * uvec4(lessThan(skip, ivec4(32)));
}
