package io.github.minepacman.monitormac

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.shapes.Capsule
import kotlin.math.abs

/** `lite`: sin refraccion ni sombras, para telefonos viejos o con poca memoria. */
class Look(val dark: Boolean, val still: Boolean, val lite: Boolean) {
    val ink = if (dark) Color.White else Color(0xFF14161B)
    val soft = ink.copy(alpha = if (dark) .76f else .78f)
    val track = ink.copy(alpha = .18f)
    /** Vidrio "regular" de Apple: ajusta la luminosidad para que se lea. */
    val card = if (dark) Color(0xFF16181D).copy(alpha = .38f) else Color.White.copy(alpha = .46f)
    val control = if (dark) Color.White.copy(alpha = .12f) else Color.White.copy(alpha = .42f)
}

val LocalLook = staticCompositionLocalOf { Look(dark = true, still = false, lite = true) }
val LocalBackdrop = staticCompositionLocalOf<Backdrop> { error("sin fondo") }

/** Vidrio plano: el fondo ya viene desenfocado, basta el tinte y el borde. */
private fun Modifier.flatGlass(shape: Shape, surface: Color, dark: Boolean) =
    background(surface, shape).border(1.dp, Brush.linearGradient(
        if (dark) listOf(Color.White.copy(alpha = .45f), Color.White.copy(alpha = .12f), Color.White.copy(alpha = .3f))
        else listOf(Color.White, Color.White.copy(alpha = .55f), Color.White)), shape)

@Composable
fun Modifier.glass(shape: Shape, surface: Color, bend: Dp = 14.dp): Modifier {
    val look = LocalLook.current
    if (look.lite) return flatGlass(shape, surface, look.dark)
    return drawBackdrop(
        backdrop = LocalBackdrop.current,
        shape = { shape },
        effects = { lens(bend.toPx(), bend.toPx() * 2) },
        highlight = { Highlight.Default.copy(width = 1.dp, blurRadius = .5.dp) },
        onDrawSurface = { drawRect(surface) },
    )
}

/** Boton de vidrio en capsula: crece y se ilumina al tocarlo. */
@Composable
fun GlassButton(
    label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, content: @Composable BoxScope.() -> Unit,
) {
    val look = LocalLook.current
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val press by animateFloatAsState(
        if (pressed) 1f else 0f,
        if (look.still) snap() else spring(dampingRatio = .5f, stiffness = 420f), label = "toque")
    val grow: GraphicsLayerScope.() -> Unit = {
        val k = if (look.still) 1f else 1f + .09f * press
        scaleX = k
        scaleY = k
    }
    val body = if (look.lite) modifier.graphicsLayer(grow)
        .flatGlass(Capsule(), look.control, look.dark)
        .drawBehind { if (press > 0f) drawRoundRect(Color.White.copy(alpha = (.22f * press).coerceIn(0f, 1f)), cornerRadius = CornerRadius(size.height / 2)) }
    else modifier.drawBackdrop(
        backdrop = LocalBackdrop.current,
        shape = { Capsule() },
        effects = { lens(10.dp.toPx(), 20.dp.toPx()) },
        highlight = { Highlight.Default.copy(width = 1.dp, blurRadius = .5.dp) },
        layerBlock = grow,
        onDrawSurface = {
            drawRect(look.control)
            if (press > 0f) drawRect(Color.White.copy(alpha = (.22f * press).coerceIn(0f, 1f)))
        },
    )
    Box(
        body
            .clickable(touch, null, enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center, content = content,
    )
}

/** Deslizador: el control se vuelve vidrio al tocarlo, como en iOS. */
@Composable
fun GlassSlider(
    label: String, value: Float, modifier: Modifier = Modifier, enabled: Boolean = true,
    onChange: (Float) -> Unit = {}, onDone: (Float) -> Unit = {},
) {
    val look = LocalLook.current
    var held by remember { mutableStateOf<Float?>(null) }
    val current by rememberUpdatedState(value)
    val change by rememberUpdatedState(onChange)
    val done by rememberUpdatedState(onDone)
    val shown = (held ?: value).coerceIn(0f, 1f)
    val press by animateFloatAsState(
        if (held != null) 1f else 0f,
        if (look.still) snap() else spring(dampingRatio = .6f, stiffness = 500f), label = "arrastre")
    BoxWithConstraints(
        modifier.height(44.dp).alpha(if (enabled) 1f else .4f)
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(shown, 0f..1f)
                if (enabled) setProgress { change(it); done(it); true }
            }
            .then(if (!enabled) Modifier else Modifier.pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()               // que no cambie de pagina
                    val start = current
                    var moved = false
                    held = start
                    try {
                        while (true) {
                            val e = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            val dx = e.position.x - down.position.x
                            if (abs(dx) > viewConfiguration.touchSlop / 2) moved = true
                            if (moved) {
                                held = (start + dx / size.width).coerceIn(0f, 1f)
                                change(held!!)
                            }
                            e.consume()
                            if (!e.pressed) {
                                val end = if (moved) held!! else (e.position.x / size.width).coerceIn(0f, 1f)
                                if (!moved) change(end)
                                done(end)
                                break
                            }
                        }
                    } finally {
                        held = null
                    }
                }
            }),
        contentAlignment = Alignment.CenterStart,
    ) {
        Spacer(Modifier.fillMaxWidth().height(7.dp).drawBehind {
            val r = CornerRadius(size.height / 2)
            drawRoundRect(look.track, cornerRadius = r)
            drawRoundRect(look.ink, size = Size((size.width * shown).coerceAtLeast(size.height), size.height), cornerRadius = r)
        })
        val travel = maxWidth - 36.dp
        Box(
            Modifier.offset { IntOffset((travel * shown).roundToPx(), 0) }.size(36.dp, 24.dp)
                .then(if (look.lite) Modifier.background(Color.White, Capsule()) else Modifier.drawBackdrop(
                    backdrop = LocalBackdrop.current,
                    shape = { Capsule() },
                    effects = { if (press > 0f) lens(8.dp.toPx() * press, 16.dp.toPx() * press) },
                    highlight = { Highlight.Default.copy(width = 1.dp, blurRadius = .5.dp) },
                    layerBlock = {
                        scaleX = 1f + .3f * press
                        scaleY = 1f + .3f * press
                    },
                    onDrawSurface = { drawRect(Color.White.copy(alpha = (1f - .72f * press).coerceIn(0f, 1f))) },
                )),
        )
    }
}
