uniform sampler3D he_Scattering;
uniform sampler3D he_Radiance;
uniform int he_Level;
#ifdef HE_COMPUTE
layout(local_size_x = 4, local_size_y = 4, local_size_z = 4) in;
layout(rgba16f, binding = 0) writeonly uniform image3D he_OutScattering;
layout(rgba16f, binding = 1) writeonly uniform image3D he_OutRadiance;
#else
flat in int he_Slice;
layout(location = 0) out vec4 scattering;
layout(location = 1) out vec4 radiance;
#endif

void main() {
    ivec3 size = max(textureSize(he_Scattering, he_Level) / 2, ivec3(1));
#ifdef HE_COMPUTE
    ivec3 cell = ivec3(gl_GlobalInvocationID);
    if (any(greaterThanEqual(cell, size))) return;
    vec4 scattering, radiance;
#else
    ivec3 cell = ivec3(ivec2(gl_FragCoord.xy), he_Slice);
#endif
    vec3 uvw = (vec3(cell) + 0.5) / vec3(size);
    scattering = textureLod(he_Scattering, uvw, float(he_Level));
    radiance = textureLod(he_Radiance, uvw, float(he_Level));
#ifdef HE_COMPUTE
    imageStore(he_OutScattering, cell, scattering);
    imageStore(he_OutRadiance, cell, radiance);
#endif
}
