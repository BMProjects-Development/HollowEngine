package ru.hollowhorizon.hollowengine.client.ui.screen

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.particles.UiParticleAnimation
import ru.hollowhorizon.hollowengine.client.ui.particles.UiParticleEmitter
import ru.hollowhorizon.hollowengine.client.ui.particles.particleBackground
import ru.hollowhorizon.hollowengine.client.ui.particles.rememberUiParticleSystem
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

@Composable
internal fun particlesDemo() {
    val smoke = rememberUiParticleSystem(remember { UiParticleEmitter.smoke() })
    val flames = rememberUiParticleSystem(remember {
        UiParticleEmitter.smoke("minecraft:flame").copy(
            rate = 24f,
            animation = UiParticleAnimation.RANDOM_FRAME,
            spawn = { area ->
                x = area.random.nextFloat() * area.width
                y = area.height
                velocityX = (area.random.nextFloat() - 0.5f) * 14f
                velocityY = -20f - area.random.nextFloat() * 30f
                lifetime = 1f + area.random.nextFloat()
                size = 10f + area.random.nextFloat() * 8f
            },
        )
    })
    var paused by remember { mutableStateOf(false) }
    Column(modifier = Modifier.style(Assets.Hollowengine.Ui.Styles.PARTICLES_DEMO_ID).scrollable(), tags = listOf("particles-demo")) {
        Text(Lang.Hollowengine.Gui.Particles.TITLE.lang, tags = listOf("title"))
        Text(Lang.Hollowengine.Gui.Particles.DESCRIPTION.lang, tags = listOf("body"))
        Row(tags = listOf("particle-previews")) {
            Box(id = "particle-smoke-preview", tags = listOf("particle-preview"), modifier = Modifier.particleBackground(smoke)) {
                Text(Lang.Hollowengine.Gui.Particles.SMOKE.lang, tags = listOf("card-title"))
            }
            Box(id = "particle-flame-preview", tags = listOf("particle-preview"), modifier = Modifier.drawBehind(flames) { drawParticles(flames) }) {
                Text(Lang.Hollowengine.Gui.Particles.FLAME.lang, tags = listOf("card-title"))
            }
        }
        Box(id = "particle-pause", tags = listOf("particle-control"), modifier = Modifier
            .input(hoverable = true, clickable = true)
            .onClick {
                paused = !paused
                smoke.paused = paused
                flames.paused = paused
            },
        ) {
            Text((if (paused) Lang.Hollowengine.Gui.Particles.RESUME else Lang.Hollowengine.Gui.Particles.PAUSE).lang)
        }
    }
}
