package com.kodastream.app.ui.fx

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import com.kodastream.app.fx.FxSettings
import com.kodastream.app.ui.components.bouncySpring
import kotlinx.coroutines.launch
import kotlin.math.min

/**
 * The current effect switches. Provided once at the root, so a change in the
 * settings page reaches every pressable surface without any of them reading
 * the preferences themselves.
 */
val LocalFx = staticCompositionLocalOf { FxSettings() }

/**
 * Press feedback for any tappable surface: the node dips slightly under the
 * finger, a soft light blooms at the touch point, and the tap sound plays when
 * the finger lifts inside the node.
 *
 * Both animations are read inside the layer and draw blocks, so a press
 * redraws the node instead of recomposing the card or row it sits in. The
 * pointer handler never consumes, so the node's own clickable, long press and
 * any scroll around it keep working; a scroll cancels the gesture and takes
 * the sound with it.
 */
@Composable
fun Modifier.fxPress(
    scaleDown: Float = 0.93f,
    sound: Boolean = true,
): Modifier {
    val fx = LocalFx.current
    val pressOn = fx.pressEnabled
    val glowOn = fx.glowEnabled
    val soundOn = sound && fx.soundEnabled
    if (!pressOn && !glowOn && !soundOn) return this

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scale = remember { Animatable(1f) }
    val glow = remember { Animatable(0f) }
    val touch = remember { mutableStateOf(Offset.Unspecified) }
    val glowColor = MaterialTheme.colorScheme.primary

    return this
        .graphicsLayer {
            if (pressOn) {
                scaleX = scale.value
                scaleY = scale.value
            }
        }
        .drawWithContent {
            drawContent()
            val level = glow.value
            if (glowOn && level > 0.01f) {
                val at = touch.value.takeIf { it.isSpecified } ?: center
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            glowColor.copy(alpha = 0.50f),
                            glowColor.copy(alpha = 0.16f),
                            Color.Transparent,
                        ),
                        center = at,
                        radius = min(size.width, size.height).coerceAtLeast(24f) * 1.5f,
                    ),
                    alpha = level,
                )
            }
        }
        .pointerInput(pressOn, glowOn, soundOn) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                touch.value = down.position
                if (pressOn) scope.launch { scale.animateTo(scaleDown, tween(90)) }
                if (glowOn) scope.launch { glow.animateTo(1f, tween(90)) }

                // Watch the pointer to the end without consuming anything, so
                // the node's own clickable still receives the same events. A
                // finger that turns into a scroll past the touch slop is not a
                // tap, and it takes the sound with it.
                var tapped = false
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (change.changedToUpIgnoreConsumed()) {
                        tapped = true
                        break
                    }
                    if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                }

                if (pressOn) scope.launch { scale.animateTo(1f, bouncySpring()) }
                if (glowOn) scope.launch { glow.animateTo(0f, tween(220)) }
                if (tapped && soundOn) FxSound.play(context)
            }
        }
}
