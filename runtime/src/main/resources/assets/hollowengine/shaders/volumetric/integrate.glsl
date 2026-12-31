uniform ivec2 he_Span;
uniform int he_MetadataLayer;

#ifdef HE_SCAN_LAYERS
layout(triangles) in;
layout(triangle_strip, max_vertices = 3) out;
flat in int sliceId[];
flat out int he_Slice;

void main() {
    int layer = sliceId[0] == he_Span.y ? he_MetadataLayer : sliceId[0];
    for (int i = 0; i < 3; ++i) {
        he_Slice = layer;
        gl_Layer = layer;
        gl_Position = gl_in[i].gl_Position;
        EmitVertex();
    }
    EndPrimitive();
}
#else
uniform sampler2D he_DepthLimit;
uniform bool he_TestDepth;
uniform float he_LastBoundary;
uniform bool he_Temporal;
uniform sampler3D he_Filtered;
uniform ivec3 he_Origin;
uniform ivec3 he_Size;

#ifdef HE_COMPUTE
layout(rgba16f, binding = 0) uniform image3D he_Cells;
#else
uniform sampler3D he_Cells;
#endif

vec4 he_Raw(ivec3 cell) {
#ifdef HE_COMPUTE
    return imageLoad(he_Cells, cell);
#else
    return texelFetch(he_Cells, cell, 0);
#endif
}

vec4 he_RaySplit(ivec2 xy) {
    float split = he_TestDepth ? texelFetch(he_DepthLimit, xy, 0).g : he_LastBoundary;
    return vec4(floor(split), fract(split), 0.0, 0.0);
}

vec4 he_FrontShare(ivec2 xy, int split) {
    vec4 front = min(he_Raw(ivec3(xy, split)), vec4(65504.0));
    vec4 back = min(he_Raw(ivec3(xy, split + 1)), vec4(65504.0));
    return front / max(front + back, vec4(1e-8));
}

vec4 he_Resolved(ivec3 cell, int split, vec4 share) {
    ivec3 p = cell - he_Origin;
    if (cell.z > split) --p.z;
    if (!he_Temporal || any(lessThan(p, ivec3(0))) || any(greaterThanEqual(p, he_Size))) return he_Raw(cell);
    vec4 filtered = texelFetch(he_Filtered, p, 0);
    if (filtered.a < 0.0) return vec4(0.0);
    if (cell.z == split) return filtered * share;
    if (cell.z == split + 1) return filtered * (1.0 - share);
    return filtered;
}

vec4 he_Segment(vec4 coefficients) {
    coefficients = min(coefficients, vec4(65504.0));
    float tau = coefficients.a;
    float transmitted = exp(-tau);
    float weight = tau < 0.001 ? 1.0 - 0.5 * tau : (1.0 - transmitted) / tau;
    return vec4(coefficients.rgb * weight, transmitted);
}

vec4 he_Append(vec4 front, vec4 back) {
    return vec4(min(front.rgb + front.a * back.rgb, vec3(65504.0)), front.a * back.a);
}

#ifdef HE_COMPUTE
layout(local_size_x = 8, local_size_y = 8) in;
void main() {
    ivec2 xy = ivec2(gl_GlobalInvocationID.xy);
    if (any(greaterThanEqual(xy, imageSize(he_Cells).xy))) return;
    vec4 knot = he_RaySplit(xy);
    int split = int(knot.x);
    vec4 share = vec4(0.0);
    if (he_Temporal && split >= he_Span.x && split + 1 < he_Span.y) share = he_FrontShare(xy, split);
    vec4 total = vec4(0.0, 0.0, 0.0, 1.0);
    for (int z = he_Span.x; z < he_Span.y; ++z) {
        ivec3 cell = ivec3(xy, z);
        total = he_Append(total, he_Segment(he_Resolved(cell, split, share)));
        imageStore(he_Cells, cell, total);
    }
    imageStore(he_Cells, ivec3(xy, he_MetadataLayer), knot);
}
#else
uniform int he_Stride;
flat in int he_Slice;
out vec4 he_Result;
vec4 he_ScanInput(ivec3 cell) {
    if (he_Stride != 1) return texelFetch(he_Cells, cell, 0);
    int split = int(he_RaySplit(cell.xy).x);
    vec4 share = vec4(0.0);
    if (he_Temporal && split < int(he_LastBoundary) && (cell.z == split || cell.z == split + 1)) {
        share = he_FrontShare(cell.xy, split);
    }
    return he_Segment(he_Resolved(cell, split, share));
}

void main() {
    ivec3 p = ivec3(ivec2(gl_FragCoord.xy), he_Slice);
    if (he_Slice == he_MetadataLayer) {
        he_Result = he_RaySplit(p.xy);
        return;
    }
    vec4 next = he_ScanInput(p);
    if (he_Slice - he_Span.x >= he_Stride) {
        ivec3 at = p - ivec3(0, 0, he_Stride);
        vec4 prev = he_ScanInput(at);
        next = he_Append(prev, next);
    }
    he_Result = next;
}
#endif
#endif
