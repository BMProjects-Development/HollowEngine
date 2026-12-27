vec3 he_PanoramaSample(vec2 uv) {
    return textureLod(he_Panorama, vec2(fract(uv.x), clamp(uv.y, 0.0, 1.0)), 0.0).rgb;
}

vec3 he_Environment(vec3 r, float roughness, vec3 lightmap, vec2 levels) {
    if (he_HasPanorama != 0) {
        float azimuth = dot(r.xz, r.xz) > 1e-10 ? atan(r.z, r.x) : 0.0;
        vec2 uv = vec2(azimuth * 0.15915494 + 0.5, acos(clamp(r.y, -1.0, 1.0)) * 0.31830989);
        float radius = roughness * roughness * 0.125;
        vec2 dx = vec2(radius, 0.0), dy = vec2(0.0, radius * 0.5);
        vec3 center = he_Linear(he_PanoramaSample(uv));
        float exposure = he_Studio ? 1.0 : max(levels.x, levels.y);
        if (radius == 0.0) return center * exposure;
        vec3 ring = he_Linear(he_PanoramaSample(uv + dx)) + he_Linear(he_PanoramaSample(uv - dx))
                  + he_Linear(he_PanoramaSample(uv + dy)) + he_Linear(he_PanoramaSample(uv - dy));
        return (2.0 * center + ring) * (exposure / 6.0);
    }
    if (he_Studio) return he_StudioEnvironment(r, roughness);

    float level = max(levels.x, levels.y);
    vec3 bounce = lightmap * level * mix(0.18, 0.38, 0.5 + 0.5 * r.y);
    if (levels.y <= 0.0 || dot(he_Celestial.xy, he_Celestial.xy) == 0.0) return bounce;
    float blur = roughness * roughness;
    float elevation = mix(r.y, 0.35, blur);
    vec3 sky = mix(he_Linear(FogColor.rgb), he_Linear(he_SkyColor), smoothstep(0.0, 0.6, elevation));
    vec2 sun = he_Celestial.xy;
    float facing = dot(r.xy, sun);
    vec2 plane = vec2(r.z, dot(r.xy, vec2(sun.y, -sun.x))) / max(abs(facing), 0.001);
    vec2 disk = plane / (facing > 0.0 ? 0.6 : 0.4) + 0.5;
    if (all(greaterThan(disk, vec2(0.0))) && all(lessThan(disk, vec2(1.0)))) {
        float phase = he_Celestial.z;
        vec2 tile = vec2(mod(phase, 4.0), floor(phase / 4.0));
        vec4 body = facing > 0.0 ? textureLod(he_Sun, disk, 0.0)
                                : textureLod(he_Moon, (tile + vec2(disk.x, 1.0 - disk.y)) / vec2(4.0, 2.0), 0.0);
        sky += he_Linear(body.rgb) * body.a * he_Celestial.w * (1.0 - roughness) * smoothstep(0.0, 0.15, r.y);
    }
    float horizon = smoothstep(-0.22 - blur, 0.18 + blur, r.y);
    return mix(bounce, sky * level, horizon * levels.y);
}
