package ru.hollowhorizon.hollowengine.client.shadergraph

/**
 * Slang functions nodes share. A shader gets each one it needs once, after the ones it depends on.
 */
enum class ShaderLibrary(val code: String, vararg val requires: ShaderLibrary) {
    GAUSSIAN(
        """
        float4 sg_weighted_source(float2 uv) {
            float4 value = sg_source(uv);
            return float4(value.rgb * value.a, value.a);
        }

        float4 sg_gaussian(float2 uv, float radius, float2 axis, float2 size, float2 pixels) {
            if (radius <= 0.0 || dot(axis, axis) == 0.0) return sg_source(uv);
            float2 physical = normalize(axis) * pixels / size;
            float span = radius * length(physical);
            float stride = max(1.0, span / 8.0);
            float sigma = max(0.5 * span / stride, 0.0001);
            float2 stepUv = normalize(physical) * stride / pixels;
            float ratio = exp(-0.5 / (sigma * sigma));
            float decay = ratio * ratio;
            float weight = 1.0;
            float total = 1.0;
            float4 sum = sg_weighted_source(uv);
            for (int i = 1; i < 12; i += 2) {
                float first = weight * ratio;
                ratio *= decay;
                weight = first * ratio;
                ratio *= decay;
                float pair = first + weight;
                if (pair < 0.000001) break;
                float2 delta = stepUv * (float(i) + weight / pair);
                sum += (sg_weighted_source(uv - delta) + sg_weighted_source(uv + delta)) * pair;
                total += 2.0 * pair;
            }
            return sum.a > 0.0 ? float4(sum.rgb / sum.a, sum.a / total) : float4(0.0);
        }
        """
    ),

    LINEAR_PROFILE(
        """
        float sg_gradient_position(float2 uv, float degrees, float2 size) {
            float angle = radians(degrees - 90.0);
            float2 axis = float2(cos(angle), sin(angle)) * size;
            return clamp(0.5 + dot(uv - 0.5, axis) / max(abs(axis.x) + abs(axis.y), 0.00001), 0.0, 1.0);
        }

        // GetDimensions emits an implicit int-to-uint conversion that GLSL 150 rejects.
        __target_intrinsic(glsl, "textureSize(${'$'}0, 0).x")
        int sg_width(Sampler2D profile);

        float sg_profile(Sampler2D profile, float count, float t) {
            if (count < 0.0) return t;
            int n = clamp(int(count), 0, sg_width(profile));
            if (n == 0) return 1.0;
            int lo = 0;
            int hi = n;
            while (lo < hi) {
                int mid = (lo + hi) / 2;
                if (profile.Load(int3(mid, 0, 0)).r <= t) lo = mid + 1;
                else hi = mid;
            }
            float2 a = profile.Load(int3(max(0, lo - 1), 0, 0)).rg;
            if (lo == 0 || lo == n) return a.y;
            float2 b = profile.Load(int3(lo, 0, 0)).rg;
            return lerp(a.y, b.y, (t - a.x) / (b.x - a.x));
        }
        """
    ),

    HASH(
        """
        float sg_hash12(float2 p) {
            float3 p3 = frac(float3(p.xyx) * 0.1031);
            p3 += dot(p3, p3.yzx + 33.33);
            return frac((p3.x + p3.y) * p3.z);
        }

        float2 sg_hash22(float2 p) {
            float3 p3 = frac(float3(p.xyx) * float3(0.1031, 0.1030, 0.0973));
            p3 += dot(p3, p3.yzx + 33.33);
            return frac((p3.xx + p3.yz) * p3.zy);
        }
        """
    ),

    VALUE_NOISE(
        """
        float sg_value_noise(float2 p) {
            float2 i = floor(p);
            float2 f = frac(p);
            f = f * f * (3.0 - 2.0 * f);
            return lerp(
                lerp(sg_hash12(i), sg_hash12(i + float2(1.0, 0.0)), f.x),
                lerp(sg_hash12(i + float2(0.0, 1.0)), sg_hash12(i + float2(1.0, 1.0)), f.x),
                f.y
            );
        }
        """,
        HASH,
    ),

    GRADIENT_NOISE(
        """
        float sg_gradient_noise(float2 p) {
            float2 i = floor(p);
            float2 f = frac(p);
            float2 u = f * f * (3.0 - 2.0 * f);
            float a = dot(sg_hash22(i) * 2.0 - 1.0, f);
            float b = dot(sg_hash22(i + float2(1.0, 0.0)) * 2.0 - 1.0, f - float2(1.0, 0.0));
            float c = dot(sg_hash22(i + float2(0.0, 1.0)) * 2.0 - 1.0, f - float2(0.0, 1.0));
            float d = dot(sg_hash22(i + float2(1.0, 1.0)) * 2.0 - 1.0, f - float2(1.0, 1.0));
            return lerp(lerp(a, b, u.x), lerp(c, d, u.x), u.y) * 0.5 + 0.5;
        }
        """,
        HASH,
    ),

    FBM(
        """
        float sg_fbm(float2 p, float octaves, float roughness) {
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
        float2 sg_voronoi(float2 p, float jitter) {
            float2 cell = floor(p);
            float2 local = frac(p);
            float nearest = 8.0;
            float id = 0.0;
            for (int y = -1; y <= 1; y++) {
                for (int x = -1; x <= 1; x++) {
                    float2 neighbor = float2(float(x), float(y));
                    float2 point = neighbor + sg_hash22(cell + neighbor) * jitter;
                    float gap = length(point - local);
                    if (gap < nearest) {
                        nearest = gap;
                        id = sg_hash12(cell + neighbor);
                    }
                }
            }
            return float2(nearest, id);
        }
        """,
        HASH,
    ),

    HASH3(
        """
        float sg_hash13(float3 p3) {
            p3 = frac(p3 * 0.1031);
            p3 += dot(p3, p3.zyx + 31.32);
            return frac((p3.x + p3.y) * p3.z);
        }

        float3 sg_hash33(float3 p3) {
            p3 = frac(p3 * float3(0.1031, 0.1030, 0.0973));
            p3 += dot(p3, p3.yxz + 33.33);
            return frac((p3.xxy + p3.yxx) * p3.zyx);
        }
        """
    ),

    VALUE_NOISE3(
        """
        float sg_value_noise3(float3 p) {
            float3 i = floor(p);
            float3 f = frac(p);
            f = f * f * (3.0 - 2.0 * f);
            return lerp(
                lerp(
                    lerp(sg_hash13(i), sg_hash13(i + float3(1.0, 0.0, 0.0)), f.x),
                    lerp(sg_hash13(i + float3(0.0, 1.0, 0.0)), sg_hash13(i + float3(1.0, 1.0, 0.0)), f.x),
                    f.y
                ),
                lerp(
                    lerp(sg_hash13(i + float3(0.0, 0.0, 1.0)), sg_hash13(i + float3(1.0, 0.0, 1.0)), f.x),
                    lerp(sg_hash13(i + float3(0.0, 1.0, 1.0)), sg_hash13(i + float3(1.0, 1.0, 1.0)), f.x),
                    f.y
                ),
                f.z
            );
        }
        """,
        HASH3,
    ),

    GRADIENT_NOISE3(
        """
        float sg_gradient_corner3(float3 cell, float3 local, float3 corner) {
            return dot(sg_hash33(cell + corner) * 2.0 - 1.0, local - corner);
        }

        float sg_gradient_noise3(float3 p) {
            float3 i = floor(p);
            float3 f = frac(p);
            float3 u = f * f * (3.0 - 2.0 * f);
            return lerp(
                lerp(
                    lerp(sg_gradient_corner3(i, f, float3(0.0, 0.0, 0.0)), sg_gradient_corner3(i, f, float3(1.0, 0.0, 0.0)), u.x),
                    lerp(sg_gradient_corner3(i, f, float3(0.0, 1.0, 0.0)), sg_gradient_corner3(i, f, float3(1.0, 1.0, 0.0)), u.x),
                    u.y
                ),
                lerp(
                    lerp(sg_gradient_corner3(i, f, float3(0.0, 0.0, 1.0)), sg_gradient_corner3(i, f, float3(1.0, 0.0, 1.0)), u.x),
                    lerp(sg_gradient_corner3(i, f, float3(0.0, 1.0, 1.0)), sg_gradient_corner3(i, f, float3(1.0, 1.0, 1.0)), u.x),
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
        float sg_fbm3(float3 p, float octaves, float roughness) {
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
        float2 sg_voronoi3(float3 p, float jitter) {
            float3 cell = floor(p);
            float3 local = frac(p);
            float nearest = 8.0;
            float id = 0.0;
            for (int z = -1; z <= 1; z++) {
                for (int y = -1; y <= 1; y++) {
                    for (int x = -1; x <= 1; x++) {
                        float3 neighbor = float3(float(x), float(y), float(z));
                        float3 point = neighbor + sg_hash33(cell + neighbor) * jitter;
                        float gap = length(point - local);
                        if (gap < nearest) {
                            nearest = gap;
                            id = sg_hash13(cell + neighbor);
                        }
                    }
                }
            }
            return float2(nearest, id);
        }
        """,
        HASH3,
    ),

    ROTATE(
        """
        float2 sg_rotate(float2 uv, float2 center, float degrees) {
            float angle = radians(degrees);
            float s = sin(angle);
            float c = cos(angle);
            float2 p = uv - center;
            return float2(p.x * c - p.y * s, p.x * s + p.y * c) + center;
        }
        """
    ),

    POLAR(
        """
        float2 sg_polar(float2 uv, float2 center) {
            float2 p = uv - center;
            return float2(length(p) * 2.0, atan2(p.y, p.x) / 6.28318530718 + 0.5);
        }
        """
    ),

    /**
     * Normals worked out per pixel from how things change between neighboring pixels, so they only
     * run in a fragment stage.
     */
    NORMALS(
        """
        float3 sg_bump(float3 normal, float3 position, float height, float strength) {
            float3 dpdx = ddx(position);
            float3 dpdy = ddy(position);
            float dhdx = ddx(height);
            float dhdy = ddy(height);
            float3 r1 = cross(dpdy, normal);
            float3 r2 = cross(normal, dpdx);
            float det = dot(dpdx, r1);
            float3 gradient = sign(det) * (dhdx * r1 + dhdy * r2);
            return normalize(abs(det) * normal - strength * gradient);
        }

        float3 sg_surface_normal(float3 position, float3 view) {
            float3 normal = normalize(cross(ddx(position), ddy(position)));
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
        float sg_shape_ellipse(float2 p, float2 size) {
            return (length(p / size) - 1.0) * min(size.x, size.y);
        }

        float sg_shape_rectangle(float2 p, float2 size, float radius) {
            float r = clamp(radius, 0.0, 1.0) * min(size.x, size.y);
            float2 d = abs(p) - size + r;
            return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - r;
        }

        float sg_shape_polygon(float2 p, float2 size, float sides) {
            float n = max(floor(sides), 3.0);
            float half_angle = 3.14159265 / n;
            float2 q = p / size;
            float angle = sg_mod(atan2(q.x, q.y) + half_angle, 2.0 * half_angle) - half_angle;
            return (length(q) * cos(angle) - cos(half_angle)) * min(size.x, size.y);
        }

        float sg_shape_ring(float2 p, float2 size, float thickness) {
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
        float4 sg_ray_sphere(float3 position, float3 center, float radius) {
            float stop = length(position);
            float3 direction = position / max(stop, 0.0001);
            float along = dot(center, direction);
            float h = along * along - dot(center, center) + radius * radius;
            if (h < 0.0) return float4(-1.0, -1.0, 0.0, 0.0);
            float s = sqrt(h);
            float enter = along - s;
            float leave = along + s;
            float inside = max(min(leave, stop) - max(enter, 0.0), 0.0);
            return float4(enter, leave, inside, leave > 0.0 ? 1.0 : 0.0);
        }

        // How far along the ray it crosses the plane through point facing normal, -1 when it never does ahead of the eye.
        float sg_ray_plane(float3 position, float3 point, float3 normal) {
            float3 direction = normalize(position);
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
