vec3 he_PackViewPosition(vec3 viewPos) {
    if (he_ClusterProjection[2].w != -1.0 || he_ClusterProjection[3].w != 0.0) return viewPos;
    float scale = -viewPos.z * gl_FragCoord.w;
    return scale > 0.0 ? viewPos / scale : viewPos;
}
