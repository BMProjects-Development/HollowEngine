uniform sampler2D extent;
uniform ivec3 grid;

vec3 lowerBound() { return -texelFetch(extent, ivec2(0, 0), 0).xyz; }
vec3 upperBound() { return texelFetch(extent, ivec2(1, 0), 0).xyz; }
vec3 voxelStep() { return (upperBound() - lowerBound()) / vec3(grid); }
vec3 voxelCenter(ivec3 cell) { return lowerBound() + (vec3(cell) + 0.5) * voxelStep(); }
