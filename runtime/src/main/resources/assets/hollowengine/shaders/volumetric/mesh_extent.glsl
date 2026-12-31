ivec3 heMeshSize() { return textureSize(he_MeshField, 0) - ivec3(0, 0, 1); }
vec3 heMeshMin() { return -texelFetch(he_MeshField, ivec3(0, 0, heMeshSize().z), 0).xyz; }
vec3 heMeshMax() { return texelFetch(he_MeshField, ivec3(1, 0, heMeshSize().z), 0).xyz; }
bool heMeshValid() { return all(greaterThan(heMeshMax(), heMeshMin())); }
