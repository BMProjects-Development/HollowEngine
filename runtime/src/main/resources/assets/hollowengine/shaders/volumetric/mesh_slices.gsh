layout(triangles) in;
layout(triangle_strip, max_vertices = 4) out;
flat in int sliceId[];
flat out int he_Slice;
uniform mat4 he_ToView;
uniform mat4 he_Projection;
uniform vec2 he_AxialScale;

void main() {
    vec3 lo = heMeshMin(), hi = heMeshMax();
    if (any(lessThanEqual(hi, lo))) return;
    mat4 toClip = he_Projection * he_ToView;
    vec4 center = toClip * vec4((lo + hi) * 0.5, 1.0);
    vec3 r = (hi - lo) * 0.5;
    vec4 extent = abs(toClip[0]) * r.x + abs(toClip[1]) * r.y + abs(toClip[2]) * r.z;
    float depth = center.w;
    float reach = extent.w;
    if (he_Z.w <= 0.0) {
        depth = -(he_ToView * vec4((lo + hi) * 0.5, 1.0)).z;
        reach = dot(abs(vec3(he_ToView[0].z, he_ToView[1].z, he_ToView[2].z)), r);
    }
    int index = sliceId[0];
    float front = max(depth - reach, he_SliceDepth(float(max(index - 1, 0))) * he_AxialScale.x);
    float back = min(depth + reach, he_SliceDepth(float(index + 1)) * he_AxialScale.y);
    if (back < front) return;

    vec2 invW = 1.0 / max(he_Z.w > 0.0 ? vec2(front, back) : vec2(center.w), vec2(1e-8));
    vec2 low = center.xy - extent.xy, high = center.xy + extent.xy;
    low = min(low * invW.x, low * invW.y);
    high = max(high * invW.x, high * invW.y);
    vec2 guard = 2.0 / he_Viewport;
    low = max(low - guard, vec2(-1.0));
    high = min(high + guard, vec2(1.0));
    if (any(greaterThanEqual(low, high))) return;
    for (int i = 0; i < 4; ++i) {
        he_Slice = index;
        gl_Layer = index - he_Crop.z;
        gl_Position = vec4((i & 1) == 0 ? low.x : high.x, i < 2 ? low.y : high.y, 0.0, 1.0);
        EmitVertex();
    }
    EndPrimitive();
}
