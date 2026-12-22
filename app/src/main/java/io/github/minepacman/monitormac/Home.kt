package io.github.minepacman.monitormac

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import android.os.SystemClock
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val Spanish = Locale.forLanguageTag("es-MX")
private val Hour = DateTimeFormatter.ofPattern("HH:mm", Spanish)
private val Day = DateTimeFormatter.ofPattern("EEEE, d 'de' MMMM", Spanish)
val CardShape = RoundedRectangle(30.dp)

@Composable
fun Label(
    text: String, size: TextUnit, modifier: Modifier = Modifier,
    color: Color = LocalLook.current.ink, weight: FontWeight = FontWeight.Normal,
    tight: Boolean = false, lines: Int = 1,
) = BasicText(
    text, modifier, maxLines = lines, overflow = TextOverflow.Ellipsis,
    style = TextStyle(color = color, fontSize = size, fontWeight = weight,
        fontFeatureSettings = "tnum", letterSpacing = if (tight) (-.03).em else TextUnit.Unspecified),
)

@Composable
fun Home(model: MacModel, wide: Boolean, onPlayer: () -> Unit, modifier: Modifier = Modifier) {
    val state = model.state
    if (wide) {
        Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.weight(1f), Arrangement.spacedBy(24.dp), Alignment.CenterVertically) {
                Clock(104.sp, Modifier.weight(1f))
                MiniPlayer(model, onPlayer, Modifier.weight(1.15f))
            }
            Row(
                Modifier.fillMaxWidth().glass(CardShape, LocalLook.current.card)
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                Arrangement.spacedBy(28.dp),
            ) { Resources(state) { Modifier.weight(1f) } }
        }
    } else {
        Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(Modifier.weight(1f), Alignment.CenterStart) { Clock(112.sp, Modifier) }
            MiniPlayer(model, onPlayer, Modifier.fillMaxWidth())
            Column(
                Modifier.fillMaxWidth().glass(CardShape, LocalLook.current.card).padding(22.dp),
                Arrangement.spacedBy(22.dp),
            ) {
                val cells = resourceCells(state)
                cells.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                        pair.forEach { Resource(it, Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Clock(size: TextUnit, modifier: Modifier) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {                 // despierta justo al cambiar el minuto
            now = System.currentTimeMillis()
            delay(60_000 - now % 60_000 + 20)
        }
    }
    val time = remember(now) { LocalDateTime.now() }
    Column(modifier) {
        Label(time.format(Hour), size, weight = FontWeight.Light, tight = true)
        Label(time.format(Day).replaceFirstChar { it.uppercase(Spanish) }, 19.sp,
            Modifier.padding(start = 6.dp), LocalLook.current.soft)
    }
}

@Composable
private fun MiniPlayer(model: MacModel, onPlayer: () -> Unit, modifier: Modifier) {
    val p = model.player
    val look = LocalLook.current
    val small = LocalConfiguration.current.run { minOf(screenHeightDp, screenWidthDp) } < 380
    Column(
        modifier.glass(CardShape, look.card).padding(if (small) 12.dp else 16.dp),
        Arrangement.spacedBy(if (small) 8.dp else 14.dp),
    ) {
        Row(
            Modifier.clickable(null, null, onClickLabel = "Abrir reproductor", onClick = onPlayer),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (p != null) {
                Thumb(model.cover, if (small) 52.dp else 76.dp)
                Spacer(Modifier.width(14.dp))
            }
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                Label(p?.title ?: "Nada en reproducción", 18.sp, weight = FontWeight.SemiBold, lines = 2)
                if (p != null) Label(
                    listOf(p.artist, p.app).filter { it.isNotBlank() }.joinToString(" · "),
                    14.sp, color = look.soft)
            }
        }
        if (p != null) {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Progress(p, Modifier.weight(1f))
                Transport(model, p, if (small) 42.dp else 48.dp)
            }
        }
    }
}

/** Anterior, pausa y siguiente; o 15 segundos si la app no cambia de pista. */
@Composable
fun Transport(model: MacModel, p: Player, height: Dp) {
    val side = Modifier.size(height * 1.1f, height)
    if (p.prev) GlassButton("Anterior", { model.skip("prev") }, side) { Glyph(Icons.Prev, height / 2) }
    else if (p.seek) GlassButton("Retroceder 15 segundos", { model.jump(-15.0) }, side) { Skip15(false) }
    GlassButton(if (p.playing) "Pausar" else "Reproducir", model::toggle, Modifier.size(height * 1.35f, height)) {
        Glyph(if (p.playing) Icons.Pause else Icons.Play, height * .62f)
    }
    if (p.next) GlassButton("Siguiente", { model.skip("next") }, side) { Glyph(Icons.Next, height / 2) }
    else if (p.seek) GlassButton("Adelantar 15 segundos", { model.jump(15.0) }, side) { Skip15(true) }
}

@Composable
private fun Skip15(forward: Boolean) = Box(contentAlignment = Alignment.Center) {
    Glyph(Icons.Back, 30.dp, Modifier.graphicsLayer { scaleX = if (forward) -1f else 1f })
    Label("15", 9.sp, Modifier.padding(top = 4.dp), weight = FontWeight.Bold)
}

@Composable
fun Thumb(cover: Cover?, height: Dp) {
    val look = LocalLook.current
    val art = cover?.backdrop != null
    // Los videos conservan su formato 16:9; los discos, el cuadrado.
    val ratio = if (cover != null && art)
        (cover.image.width.toFloat() / cover.image.height).coerceIn(1f, 16f / 9f) else 1f
    val shape = RoundedRectangle(16.dp)
    Box(
        Modifier.height(height).aspectRatio(ratio).clip(shape)
            .background(if (art) Color.Transparent else look.track),
        Alignment.Center,
    ) {
        if (cover == null) Glyph(Icons.Music, 32.dp, tint = look.soft)
        else Image(cover.image, null,
            if (art) Modifier.fillMaxSize() else Modifier.fillMaxSize().padding(8.dp),
            contentScale = if (art) ContentScale.Crop else ContentScale.Fit)
    }
}

fun clock(s: Double): String {
    val t = s.toInt()
    return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60)
    else "%d:%02d".format(t / 60, t % 60)
}

@Composable
fun livePosition(p: Player): Double {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(p) {
        do {
            now = SystemClock.elapsedRealtime()
            delay(1000)
        } while (p.playing)
    }
    return p.positionAt(maxOf(now, p.receivedAt))
}

@Composable
private fun Progress(p: Player, modifier: Modifier) {
    val pos = livePosition(p)
    val look = LocalLook.current
    Column(modifier, Arrangement.spacedBy(6.dp)) {
        if (p.duration != null) Bar((pos / p.duration).toFloat(), look.ink)
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Label(clock(pos), 12.sp, color = look.soft)
            if (p.duration != null) Label(clock(p.duration), 12.sp, color = look.soft)
        }
    }
}

@Composable
fun Bar(fraction: Float, color: Color) {
    val track = LocalLook.current.track
    Spacer(Modifier.fillMaxWidth().height(6.dp).drawBehind {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = r)
        val w = size.width * fraction.coerceIn(0f, 1f)
        if (w > 0) drawRoundRect(color, size = Size(w.coerceAtLeast(size.height), size.height), cornerRadius = r)
    })
}

private class Cell(
    val name: String, val pct: Int?, val note: String?, val alert: Boolean,
    val value: String? = pct?.let { "$it%" },
)

/** Conectada y sin cargar: la Mac usa solo el adaptador, y el % de bateria no aporta. */
private val MacState.adapterOnly get() = plugged && !charging

/** De donde sale la energia, para la grafica. */
fun source(s: MacState) = when {
    s.adapterOnly -> "Adaptador"
    else -> s.battery?.let { (if (s.charging) "Cargando " else "Batería ") + "$it%" }
}

/** La barra compara el consumo con lo que puede dar el adaptador. */
private fun energyCell(s: MacState?): Cell {
    val watts = s?.watts?.let { "$it W" }
    if (s?.adapterOnly == true) return Cell("Adaptador de corriente",
        if (s.watts != null && s.adapter != null && s.adapter > 0) (100 * s.watts / s.adapter).toInt() else null,
        null, false, watts)
    return Cell(if (s?.charging == true) "Cargando" else "Batería", s?.battery, watts,
        s != null && !s.plugged && (s.battery ?: 100) < 20)
}

private fun resourceCells(s: MacState?) = listOf(
    Cell("CPU", s?.cpu, s?.cpuTemp?.let { "$it °C" }, (s?.cpu ?: 0) > 85),
    Cell("RAM", s?.ram, if (s?.ramUsed != null) "${s.ramUsed} de ${s.ramTotal} GB" else null, (s?.ram ?: 0) > 85),
    Cell("GPU", s?.gpu, s?.gpuTemp?.let { "$it °C" }, (s?.gpu ?: 0) > 85),
    energyCell(s),
)

@Composable
private fun Resources(s: MacState?, cell: () -> Modifier) =
    resourceCells(s).forEach { Resource(it, cell()) }

@Composable
private fun Resource(c: Cell, modifier: Modifier) {
    val look = LocalLook.current
    Column(modifier, Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Label(c.name, 14.sp, color = look.soft)
            if (c.note != null) Label(c.note, 13.sp, color = look.soft)
        }
        Label(c.value ?: "–", 26.sp, weight = FontWeight.Medium)
        Bar((c.pct ?: 0) / 100f, if (c.alert) Color(0xFFFF6B4A) else look.ink)
    }
}
