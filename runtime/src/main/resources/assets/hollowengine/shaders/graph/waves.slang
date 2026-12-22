// Sample Slang File node. The same signature works in material and post graphs.
float3 waves(float2 uv, float time)
{
    float wave = 0.5 + 0.5 * sin(uv.x * 18.0 + uv.y * 6.0 - time * 3.0);
    return lerp(float3(0.03, 0.15, 0.34), float3(0.28, 0.94, 0.88), wave);
}
