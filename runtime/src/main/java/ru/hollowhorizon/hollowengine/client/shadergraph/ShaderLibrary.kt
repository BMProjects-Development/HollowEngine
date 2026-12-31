package ru.hollowhorizon.hollowengine.client.shadergraph

/**
 * GLSL functions nodes share. A shader gets each one it needs once, after the ones it depends on.
 */
enum class ShaderLibrary(val code: String, vararg val requires: ShaderLibrary) {
    SRGB(
        """
        vec3 sg_decode_srgb(vec3 rgb) {
            return mix(rgb / 12.92, pow(max((rgb + 0.055) / 1.055, vec3(0.0)), vec3(2.4)), step(vec3(0.04045), rgb));
        }

        vec4 sg_encode_tint(vec4 color) {
            vec3 rgb = max(color.rgb, vec3(0.0));
            vec3 encoded = mix(12.92 * rgb, 1.055 * pow(rgb, vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), rgb));
            return vec4(encoded, color.a);
        }
        """
    ),

    GAUSSIAN(
        """
        vec4 sg_weighted_source(vec2 uv) {
            vec4 value = sg_source(uv);
            return vec4(value.rgb * value.a, value.a);
        }

        vec4 sg_gaussian(vec2 uv, float radius, vec2 axis, vec2 size, vec2 pixels) {
            if (radius <= 0.0 || dot(axis, axis) == 0.0) return sg_source(uv);
            vec2 physical = normalize(axis) * pixels / size;
            float span = radius * length(physical);
            float stride = max(1.0, span / 8.0);
            float sigma = max(0.5 * span / stride, 0.0001);
            vec2 stepUv = normalize(physical) * stride / pixels;
            float ratio = exp(-0.5 / (sigma * sigma));
            float decay = ratio * ratio;
            float weight = 1.0;
            float total = 1.0;
            vec4 sum = sg_weighted_source(uv);
            for (int i = 1; i < 12; i += 2) {
                float first = weight * ratio;
                ratio *= decay;
                weight = first * ratio;
                ratio *= decay;
                float pair = first + weight;
                if (pair < 0.000001) break;
                vec2 delta = stepUv * (float(i) + weight / pair);
                sum += (sg_weighted_source(uv - delta) + sg_weighted_source(uv + delta)) * pair;
                total += 2.0 * pair;
            }
            return sum.a > 0.0 ? vec4(sum.rgb / sum.a, sum.a / total) : vec4(0.0);
        }
        """
    ),

    LINEAR_PROFILE(
        """
        float sg_gradient_position(vec2 uv, float degrees, vec2 size) {
            float angle = radians(degrees - 90.0);
            vec2 axis = vec2(cos(angle), sin(angle)) * size;
            return clamp(0.5 + dot(uv - 0.5, axis) / max(abs(axis.x) + abs(axis.y), 0.00001), 0.0, 1.0);
        }

        float sg_profile(sampler2D profile, float count, float t) {
            if (count < 0.0) return t;
            int n = clamp(int(count), 0, textureSize(profile, 0).x);
            if (n == 0) return 1.0;
            int lo = 0;
            int hi = n;
            while (lo < hi) {
                int mid = (lo + hi) / 2;
                if (texelFetch(profile, ivec2(mid, 0), 0).r <= t) lo = mid + 1;
                else hi = mid;
            }
            vec2 a = texelFetch(profile, ivec2(max(0, lo - 1), 0), 0).rg;
            if (lo == 0 || lo == n) return a.y;
            vec2 b = texelFetch(profile, ivec2(lo, 0), 0).rg;
            return mix(a.y, b.y, (t - a.x) / (b.x - a.x));
        }
        """
    ),

    HASH(
        """
        float sg_hash12(vec2 p) {
            vec3 p3 = fract(vec3(p.xyx) * 0.1031);
            p3 += dot(p3, p3.yzx + 33.33);
            return fract((p3.x + p3.y) * p3.z);
        }

        vec2 sg_hash22(vec2 p) {
            vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
            p3 += dot(p3, p3.yzx + 33.33);
            return fract((p3.xx + p3.yz) * p3.zy);
        }
        """
    ),

    VALUE_NOISE(
        """
        float sg_value_noise(vec2 p) {
            vec2 i = floor(p);
            vec2 f = fract(p);
            f = f * f * (3.0 - 2.0 * f);
            return mix(
                mix(sg_hash12(i), sg_hash12(i + vec2(1.0, 0.0)), f.x),
                mix(sg_hash12(i + vec2(0.0, 1.0)), sg_hash12(i + vec2(1.0, 1.0)), f.x),
                f.y
            );
        }
        """,
        HASH,
    ),

    GRADIENT_NOISE(
        """
        float sg_gradient_noise(vec2 p) {
            vec2 i = floor(p);
            vec2 f = fract(p);
            vec2 u = f * f * (3.0 - 2.0 * f);
            float a = dot(sg_hash22(i) * 2.0 - 1.0, f);
            float b = dot(sg_hash22(i + vec2(1.0, 0.0)) * 2.0 - 1.0, f - vec2(1.0, 0.0));
            float c = dot(sg_hash22(i + vec2(0.0, 1.0)) * 2.0 - 1.0, f - vec2(0.0, 1.0));
            float d = dot(sg_hash22(i + vec2(1.0, 1.0)) * 2.0 - 1.0, f - vec2(1.0, 1.0));
            return mix(mix(a, b, u.x), mix(c, d, u.x), u.y) * 0.5 + 0.5;
        }
        """,
        HASH,
    ),

    FBM(
        """
        float sg_fbm(vec2 p, float octaves, float roughness) {
            float sum = 0.0;
            float amplitude = 0.5;
            float total = 0.0;
            for (int octave = 0; octave < 8; octave++) {
                if (float(octave) >= octaves) break;
                sum += amplitude * sg_gradient_noise(p);
                total += amplitude;
                p = p * 2.03 + 17.1;
                amplitude *= roughness;
            }
            return total > 0.0 ? sum / total : 0.0;
        }
        """,
        GRADIENT_NOISE,
    ),

    VORONOI(
        """
        vec2 sg_voronoi(vec2 p, float jitter) {
            vec2 cell = floor(p);
            vec2 local = fract(p);
            float nearest = 8.0;
            float id = 0.0;
            for (int y = -1; y <= 1; y++) {
                for (int x = -1; x <= 1; x++) {
                    vec2 neighbor = vec2(float(x), float(y));
                    vec2 point = neighbor + sg_hash22(cell + neighbor) * jitter;
                    float gap = length(point - local);
                    if (gap < nearest) {
                        nearest = gap;
                        id = sg_hash12(cell + neighbor);
                    }
                }
            }
            return vec2(nearest, id);
        }
        """,
        HASH,
    ),

    HASH3(
        """
        float sg_hash13(vec3 p3) {
            p3 = fract(p3 * 0.1031);
            p3 += dot(p3, p3.zyx + 31.32);
            return fract((p3.x + p3.y) * p3.z);
        }

        vec3 sg_hash33(vec3 p3) {
            p3 = fract(p3 * vec3(0.1031, 0.1030, 0.0973));
            p3 += dot(p3, p3.yxz + 33.33);
            return fract((p3.xxy + p3.yxx) * p3.zyx);
        }
        """
    ),

    VALUE_NOISE3(
        """
        float sg_value_noise3(vec3 p) {
            vec3 i = floor(p);
            vec3 f = fract(p);
            f = f * f * (3.0 - 2.0 * f);
            return mix(
                mix(
                    mix(sg_hash13(i), sg_hash13(i + vec3(1.0, 0.0, 0.0)), f.x),
                    mix(sg_hash13(i + vec3(0.0, 1.0, 0.0)), sg_hash13(i + vec3(1.0, 1.0, 0.0)), f.x),
                    f.y
                ),
                mix(
                    mix(sg_hash13(i + vec3(0.0, 0.0, 1.0)), sg_hash13(i + vec3(1.0, 0.0, 1.0)), f.x),
                    mix(sg_hash13(i + vec3(0.0, 1.0, 1.0)), sg_hash13(i + vec3(1.0, 1.0, 1.0)), f.x),
                    f.y
                ),
                f.z
            );
        }
        """,
        HASH3,
    ),

    FILTERED_NOISE3(
        """
        float sg_filtered_noise3(vec3 p, vec3 footprint, float octaves, float roughness) {
            const mat3 turn = mat3(0.0, 0.8, 0.6, -0.8, 0.36, -0.48, -0.6, -0.48, 0.64);
            float width = length(footprint) * 0.57735027;
            float amplitude = 1.0;
            float weight = 0.0;
            float sum = 0.0;
            for (int octave = 0; octave < 8; ++octave) {
                if (float(octave) >= octaves || width >= 1.0 || amplitude <= 0.0) break;
                float fade = (1.0 - smoothstep(0.3, 1.0, width)) * min(1.0, octaves - float(octave));
                sum += amplitude * fade * (sg_value_noise3(p) - 0.5);
                weight += amplitude * fade;
                p = turn * p * 2.03 + vec3(9.7, 17.1, 23.8);
                width *= 2.03;
                amplitude *= clamp(roughness, 0.0, 1.0);
            }
            return 0.5 + sum / max(weight, 1.0);
        }
        """,
        VALUE_NOISE3,
    ),

    GRADIENT_NOISE3(
        """
        float sg_gradient_corner3(vec3 cell, vec3 local, vec3 corner) {
            return dot(sg_hash33(cell + corner) * 2.0 - 1.0, local - corner);
        }

        float sg_gradient_noise3(vec3 p) {
            vec3 i = floor(p);
            vec3 f = fract(p);
            vec3 u = f * f * (3.0 - 2.0 * f);
            return mix(
                mix(
                    mix(sg_gradient_corner3(i, f, vec3(0.0, 0.0, 0.0)), sg_gradient_corner3(i, f, vec3(1.0, 0.0, 0.0)), u.x),
                    mix(sg_gradient_corner3(i, f, vec3(0.0, 1.0, 0.0)), sg_gradient_corner3(i, f, vec3(1.0, 1.0, 0.0)), u.x),
                    u.y
                ),
                mix(
                    mix(sg_gradient_corner3(i, f, vec3(0.0, 0.0, 1.0)), sg_gradient_corner3(i, f, vec3(1.0, 0.0, 1.0)), u.x),
                    mix(sg_gradient_corner3(i, f, vec3(0.0, 1.0, 1.0)), sg_gradient_corner3(i, f, vec3(1.0, 1.0, 1.0)), u.x),
                    u.y
                ),
                u.z
            ) * 0.5 + 0.5;
        }
        """,
        HASH3,
    ),

    FBM3(
        """
        float sg_fbm3(vec3 p, float octaves, float roughness) {
            float sum = 0.0;
            float amplitude = 0.5;
            float total = 0.0;
            for (int octave = 0; octave < 8; octave++) {
                if (float(octave) >= octaves) break;
                sum += amplitude * sg_gradient_noise3(p);
                total += amplitude;
                p = p * 2.03 + 17.1;
                amplitude *= roughness;
            }
            return total > 0.0 ? sum / total : 0.0;
        }
        """,
        GRADIENT_NOISE3,
    ),

    VORONOI3(
        """
        vec2 sg_voronoi3(vec3 p, float jitter) {
            vec3 cell = floor(p);
            vec3 local = fract(p);
            float nearest = 8.0;
            float id = 0.0;
            for (int z = -1; z <= 1; z++) {
                for (int y = -1; y <= 1; y++) {
                    for (int x = -1; x <= 1; x++) {
                        vec3 neighbor = vec3(float(x), float(y), float(z));
                        vec3 point = neighbor + sg_hash33(cell + neighbor) * jitter;
                        float gap = length(point - local);
                        if (gap < nearest) {
                            nearest = gap;
                            id = sg_hash13(cell + neighbor);
                        }
                    }
                }
            }
            return vec2(nearest, id);
        }
        """,
        HASH3,
    ),

    ROTATE(
        """
        vec2 sg_rotate(vec2 uv, vec2 center, float degrees) {
            float angle = radians(degrees);
            float s = sin(angle);
            float c = cos(angle);
            vec2 p = uv - center;
            return vec2(p.x * c - p.y * s, p.x * s + p.y * c) + center;
        }
        """
    ),

    POLAR(
        """
        vec2 sg_polar(vec2 uv, vec2 center) {
            vec2 p = uv - center;
            return vec2(length(p) * 2.0, atan(p.y, p.x) / 6.28318530718 + 0.5);
        }
        """
    ),

    /** Explicit mip selection for textures sampled inside a divergent volume ray march. */
    VOLUME_SAMPLE(
        """
        vec4 sg_volume_sample(sampler2D tex, vec2 uv, vec3 stepSize) {
            vec2 size = vec2(textureSize(tex, 0));
            vec3 stepWidth = abs(stepSize);
            float span = max(stepWidth.x, max(stepWidth.y, stepWidth.z)) * max(size.x, size.y);
            return textureLod(tex, uv, max(0.0, log2(max(span, 1.0))));
        }
        """
    ),

    /**
     * Normals worked out per pixel from how things change between neighboring pixels, so they only
     * run in a fragment stage.
     */
    NORMALS(
        """
        vec3 sg_bump(vec3 normal, vec3 position, float height, float strength) {
            vec3 dpdx = dFdx(position);
            vec3 dpdy = dFdy(position);
            float dhdx = dFdx(height);
            float dhdy = dFdy(height);
            vec3 r1 = cross(dpdy, normal);
            vec3 r2 = cross(normal, dpdx);
            float det = dot(dpdx, r1);
            vec3 gradient = sign(det) * (dhdx * r1 + dhdy * r2);
            return normalize(abs(det) * normal - strength * gradient);
        }

        vec3 sg_surface_normal(vec3 position, vec3 view) {
            vec3 normal = normalize(cross(dFdx(position), dFdy(position)));
            return dot(normal, view) < 0.0 ? -normal : normal;
        }
        """
    ),

    /**
     * Signed distances to shapes centered on the surface, negative inside. `p` runs from -1 to 1
     * across the surface and `size` is the half extent of the shape in the same units.
     */
    SHAPES(
        """
        float sg_shape_ellipse(vec2 p, vec2 size) {
            return (length(p / size) - 1.0) * min(size.x, size.y);
        }

        float sg_shape_rectangle(vec2 p, vec2 size, float radius) {
            float r = clamp(radius, 0.0, 1.0) * min(size.x, size.y);
            vec2 d = abs(p) - size + r;
            return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - r;
        }

        float sg_shape_polygon(vec2 p, vec2 size, float sides) {
            float n = max(floor(sides), 3.0);
            float half_angle = 3.14159265 / n;
            vec2 q = p / size;
            float angle = mod(atan(q.x, q.y) + half_angle, 2.0 * half_angle) - half_angle;
            return (length(q) * cos(angle) - cos(half_angle)) * min(size.x, size.y);
        }

        float sg_shape_ring(vec2 p, vec2 size, float thickness) {
            return abs(sg_shape_ellipse(p, size)) - thickness * 0.5;
        }

        float sg_shape_mask(float distance, float softness) {
            float m = clamp(-distance / max(softness, 0.0001), 0.0, 1.0);
            return m * m * (3.0 - 2.0 * m);
        }
        """
    ),

    /**
     * The ray from the eye toward `position`, which stops there: the scene, or the surface being drawn.
     * Everything is in the space of the position, the eye at its origin; distances are along the ray.
     */
    RAYS(
        """
        // Where the ray enters and leaves the sphere, how far it runs inside it before it stops, and 1 when it meets it at all.
        vec4 sg_ray_sphere(vec3 position, vec3 center, float radius) {
            float stop = length(position);
            vec3 direction = position / max(stop, 0.0001);
            float along = dot(center, direction);
            float h = along * along - dot(center, center) + radius * radius;
            if (h < 0.0) return vec4(-1.0, -1.0, 0.0, 0.0);
            float s = sqrt(h);
            float enter = along - s;
            float leave = along + s;
            float inside = max(min(leave, stop) - max(enter, 0.0), 0.0);
            return vec4(enter, leave, inside, leave > 0.0 ? 1.0 : 0.0);
        }

        // How far along the ray it crosses the plane through point facing normal, -1 when it never does ahead of the eye.
        float sg_ray_plane(vec3 position, vec3 point, vec3 normal) {
            vec3 direction = normalize(position);
            float facing = dot(direction, normal);
            if (abs(facing) < 0.00001) return -1.0;
            float hit = dot(point, normal) / facing;
            return hit > 0.0 ? hit : -1.0;
        }
        """
    );

    companion object {
        /** [libraries] and everything they need, each once, dependencies first. */
        fun ordered(libraries: Collection<ShaderLibrary>): List<ShaderLibrary> {
            val out = LinkedHashSet<ShaderLibrary>()
            fun visit(library: ShaderLibrary) {
                if (library in out) return
                library.requires.forEach(::visit)
                out += library
            }
            libraries.sortedBy { it.ordinal }.forEach(::visit)
            return out.toList()
        }
    }
}
