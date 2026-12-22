// float broken(float2 bad) {}
float3 tint(float2 uv, float time, float4 state) {
    return float3(uv, time) * state.xyz;
}

void split(in float2 uv, out float first, out float second) {
    first = uv.x;
    second = uv.y;
}

float3 shade(inout float amount, out float mask, float time) {
    amount += time;
    mask = frac(amount);
    return float3(amount, mask, time);
}
