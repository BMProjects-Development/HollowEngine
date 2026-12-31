uniform mat4 he_Local;
uniform mat4 he_ToView;
uniform vec3 he_AxisScale;
uniform float he_Shell;
uniform int he_Shape;
uniform vec4 he_Parameters;
uniform vec4 he_Path;
uniform vec2 he_RibbonV;
uniform vec4 he_Start;
uniform vec4 he_End;

struct HePoint {
    vec3 local;
    vec3 generated;
    vec3 normal;
    vec2 uv;
    float along;
    float age;
    vec4 tint;
};

vec3 he_Direction(vec3 p) {
    return p * inversesqrt(max(1e-20, dot(p, p)));
}

vec3 he_EdgeNormal(vec3 gradient, vec3 surfaceNormal) {
    return he_Direction(dot(gradient, surfaceNormal) < 0.0 ? -gradient : gradient);
}

vec2 he_Polar(vec3 p) {
    float u = dot(p.xz, p.xz) > 0.0 ? fract(atan(p.z, p.x) * 0.159154943) : 0.0;
    return vec2(u, 0.5 - asin(clamp(p.y, -1.0, 1.0)) * 0.318309886);
}

float he_LightBoundary(vec3 p, out vec3 normal) {
    float edge = length(p) - he_Parameters.x;
    normal = he_Direction(p);
    float cosine = he_Parameters.y;
    if (cosine < 0.0) return edge;
    vec2 slope = he_Parameters.zw;
    if (slope.y > 0.0) {
        vec2 inv = inversesqrt(1.0 + slope * slope);
        vec2 wall = (abs(p.xy) + slope * p.z) * inv;
        if (wall.x > max(wall.y, edge)) normal = vec3(sign(p.x), 0.0, slope.x) * inv.x;
        else if (wall.y > edge) normal = vec3(0.0, sign(p.y), slope.y) * inv.y;
        return max(edge, max(wall.x, wall.y));
    }
    float sine = sqrt(max(1.0 - cosine * cosine, 0.0));
    float wall = length(p.xy) * cosine + p.z * sine;
    if (wall > edge) normal = vec3(he_Direction(vec3(p.xy, 0.0)).xy * cosine, sine);
    return max(edge, wall);
}

vec2 he_ConeSlope() {
    if (he_Parameters.w > 0.0) return he_Parameters.zw;
    float cosine = he_Parameters.y;
    return vec2(sqrt(max(1.0 - cosine * cosine, 0.0)) / max(cosine, 1e-6));
}

float he_Distance(vec3 v, out HePoint point, float radius) {
    vec3 p = (he_Local * vec4(v, 1.0)).xyz;
    point.local = p;
    point.generated = p + 0.5;
    point.normal = vec3(0.0, 1.0, 0.0);
    point.uv = vec2(0.0);
    point.tint = he_Start;
    point.along = 0.0;
    point.age = 0.0;
#ifdef HE_MESH_GEOMETRY
    if (!heMeshValid()) return 1e30;
    point.generated = (p - heMeshMin()) / (heMeshMax() - heMeshMin());
    vec3 closest;
    mat3 rows = transpose(mat3(he_Local));
    float reach = radius * max(length(rows[0]), max(length(rows[1]), length(rows[2])));
    float d = heMeshDistance(p, point.normal, point.uv, closest, reach);
    if (d >= 1e20) return d;
    return sign(d) * length(mat3(he_ToView) * (p - closest));
#else
    if (he_Shape == HE_LIGHT) {
        float range = he_Parameters.x;
        float len = length(p);
        point.generated = 0.5 + 0.5 * p / range;
        float edge = he_LightBoundary(p, point.normal);
        point.uv = he_Polar(he_Direction(p));
        point.along = len / range;
        if (he_Parameters.y >= 0.0) {
            float axial = -p.z;
            vec2 slope = he_ConeSlope();
            point.uv = 0.5 + p.xy * vec2(0.5, -0.5) / max(vec2(1e-6), axial * slope);
            point.along = axial / range;
            point.generated = vec3(point.uv, point.along);
        }
        return edge;
    }
    if (he_Shape == HE_SEGMENT) {
        float piece = he_Parameters.z;
        float t = clamp(p.z / piece, 0.0, 1.0);
        float radius = mix(he_Parameters.x, he_Parameters.y, t);
        vec3 delta = p - vec3(0.0, 0.0, t * piece);
        point.age = mix(he_Path.z, he_Path.w, t);
        point.along = mix(he_Path.x, he_Path.y, t);
        point.tint = mix(he_Start, he_End, t);
        point.normal = he_Direction(delta);
        point.uv = vec2(length(p.xy) / max(radius, 1e-6), mix(he_RibbonV.x, he_RibbonV.y, t));
        point.generated = vec3(0.5 + p.xy / max(2.0 * radius, 1e-6), point.along);
        return length(delta) - radius;
    }
    vec3 side = mix(vec3(-1.0), vec3(1.0), greaterThanEqual(p, vec3(0.0)));
    vec3 shortAxis = he_AxisScale.x <= he_AxisScale.z ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 0.0, 1.0);
    if (he_Shape == HE_SPHERE) {
        if (he_AxisScale.y < min(he_AxisScale.x, he_AxisScale.z)) shortAxis = vec3(0.0, 1.0, 0.0);
        point.normal = dot(p, p) > 0.0 ? he_Direction(p) : shortAxis;
        point.uv = he_Polar(point.normal);
        return (length(p) - 0.5) / max(1e-6, length(transpose(mat3(he_Local)) * point.normal));
    }
    if (he_Shape == HE_CYLINDER) {
        vec3 radial = dot(p.xz, p.xz) > 0.0 ? he_Direction(vec3(p.x, 0.0, p.z)) : shortAxis;
        float radialScale = 1.0 / max(1e-6, length(transpose(mat3(he_Local)) * radial));
        float r = (length(p.xz) - 0.5) * radialScale;
        float h = (abs(p.y) - 0.5) * he_AxisScale.y;
        bool closed = he_Parameters.x > 0.0;
        bool cap = closed && h > r;
        point.normal = cap ? vec3(0.0, side.y, 0.0) : radial;
        point.uv = cap ? radial.xz * min(length(p.xz), 0.5) + 0.5
                       : vec2(he_Polar(radial).x, clamp(0.5 - p.y, 0.0, 1.0));
        vec2 outside = vec2(closed ? max(r, 0.0) : r, max(h, 0.0));
        if (h > 0.0 && (!closed || r > 0.0)) {
            vec3 gradient = radial * (r * radialScale) + vec3(0.0, side.y * h * he_AxisScale.y, 0.0);
            point.normal = he_EdgeNormal(gradient, point.normal);
        }
        return length(outside) + (closed ? min(max(r, h), 0.0) : 0.0);
    }
    vec3 halfSize = vec3(0.5, 0.5, he_Shape == HE_PLANE ? 0.0 : 0.5);
    vec3 q = (abs(p) - halfSize) * he_AxisScale;
    vec3 surface = clamp(p, -halfSize, halfSize);
    if (he_Shape == HE_PLANE) {
        point.normal = vec3(0.0, 0.0, 1.0);
        point.uv = vec2(surface.x, -surface.y) + 0.5;
    } else if (q.x >= max(q.y, q.z)) {
        point.normal = vec3(side.x, 0.0, 0.0);
        point.uv = vec2(-side.x * surface.z, -surface.y) + 0.5;
    } else if (q.y >= q.z) {
        point.normal = vec3(0.0, side.y, 0.0);
        point.uv = vec2(surface.x, side.y * surface.z) + 0.5;
    } else {
        point.normal = vec3(0.0, 0.0, side.z);
        point.uv = vec2(side.z * surface.x, -surface.y) + 0.5;
    }
    vec3 outside = max(q, vec3(0.0));
    float distanceOutside = length(outside);
    if (distanceOutside > 0.0) {
        point.normal = he_EdgeNormal(side * outside * he_AxisScale, point.normal);
    }
    return distanceOutside + min(max(q.x, max(q.y, q.z)), 0.0);
#endif
}
