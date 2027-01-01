const int HE_SHADOW_STEPS = 3;
const float HE_SHADOW_GROWTH = 2.0;

float he_ShadowStep(vec3 delta) {
    return 0.06 / max(length(delta), 1e-6);
}
