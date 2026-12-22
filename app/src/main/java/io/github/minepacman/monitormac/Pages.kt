package io.github.minepacman.monitormac

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import com.kyant.shapes.RoundedRectangle
import kotlin.math.ceil

// ---------- Reproductor ----------

@Composable
fun PlayerPage(model: MacModel, wide: Boolean, modifier: Modifier) {
    if (wide) Row(modifier.fillMaxSize(), Arrangement.spacedBy(28.dp), Alignment.CenterVertically) {
        BigArt(model, Modifier.weight(1f).fillMaxHeight())
        Column(Modifier.weight(1.1f), Arrangement.spacedBy(10.dp)) { PlayerControls(model, 60.dp) }
    } else Column(modifier.fillMaxSize(), Arrangement.spacedBy(20.dp)) {
        BigArt(model, Modifier.weight(1f).fillMaxWidth())
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { PlayerControls(model, 68.dp) }
    }
}

@Composable
private fun BigArt(model: MacModel, modifier: Modifier) = BoxWithConstraints(modifier, Alignment.Center) {
    val look = LocalLook.current
    val cover = model.cover
    val art = cover?.backdrop != null
    val ratio = if (cover != null && art) cover.image.width.toFloat() / cover.image.height else 1f
    val height = min(maxHeight, maxWidth / ratio)
    val side = if (art) height else min(height, 220.dp)
    Box(
        Modifier.size(side * ratio, side).clip(RoundedRectangle(28.dp))
            .background(if (art) look.track.copy(alpha = 0f) else look.track),
        Alignment.Center,
    ) {
        when {
            cover == null -> Glyph(Icons.Music, 72.dp, tint = look.soft)
            art -> Image(cover.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else -> Image(cover.image, null, Modifier.size(side * .6f))
        }
    }
}

@Composable
private fun ColumnScope.PlayerControls(model: MacModel, button: Dp) {
    val p = model.state?.player
    val look = LocalLook.current
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Label(p?.title ?: "Nada en reproducción", 24.sp, weight = FontWeight.SemiBold, lines = 2)
        if (p != null) Label(listOf(p.artist, p.app).filter { it.isNotBlank() }.joinToString(" · "),
            16.sp, color = look.soft)
    }
    if (p != null) {
        if (p.duration != null) Seek(model, p, p.duration)
        Row(Modifier.align(Alignment.CenterHorizontally), Arrangement.spacedBy(16.dp)) {
            Transport(model, p, button)
        }
    }
    val s = model.state
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        GlassButton(if (s?.muted == true) "Activar sonido" else "Silenciar", model::toggleMute,
            Modifier.size(52.dp, 44.dp), enabled = s != null) {
            Glyph(if (s?.muted == true) Icons.Muted else Icons.Speaker, 24.dp)
        }
        // Sin nivel: la salida actual (HDMI, por ejemplo) no permite cambiarlo.
        GlassSlider("Volumen", if (s?.muted == true) 0f else (s?.volume ?: 0) / 100f, Modifier.weight(1f),
            enabled = s?.volume != null, onChange = { model.setVolume((it * 100).toInt()) })
        Label("${if (s?.muted == true) 0 else s?.volume ?: "–"}", 15.sp, Modifier.width(30.dp), look.soft)
    }
}

@Composable
private fun Seek(model: MacModel, p: Player, duration: Double) {
    var target by remember { mutableStateOf<Float?>(null) }
    val pos = livePosition(p)
    val look = LocalLook.current
    Column {
        GlassSlider("Posición", (pos / duration).toFloat(), Modifier.fillMaxWidth(), enabled = p.seek,
            onChange = { target = it },
            onDone = { target = null; model.seekTo(it * duration) })
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Label(clock(target?.let { it * duration } ?: pos), 13.sp, color = look.soft)
            Label(clock(duration), 13.sp, color = look.soft)
        }
    }
}

// ---------- Sistema ----------

@Composable
fun SystemPage(model: MacModel, wide: Boolean, modifier: Modifier) {
    val s = model.state
    val i = model.system
    val peak = i?.watts?.filterNotNull()?.maxOrNull() ?: 0f
    val top = (ceil(peak / 10) * 10).coerceAtLeast(20f)
    val charts: List<@Composable (Modifier) -> Unit> = listOf(
        { m -> Chart("CPU", s?.cpu?.let { "$it%" }, s?.cpuTemp?.let { "$it °C" }, i?.cpu, 100f, m) },
        { m -> Chart("RAM", s?.ram?.let { "$it%" }, s?.ramUsed?.let { "$it de ${s.ramTotal} GB" }, i?.ram, 100f, m) },
        { m -> Chart("GPU", s?.gpu?.let { "$it%" }, s?.gpuTemp?.let { "$it °C" }, i?.gpu, 100f, m) },
        { m -> Chart("Energía", s?.watts?.let { "$it W" }, s?.battery?.let { "Batería $it%" }, i?.watts, top, m) },
    )
    val grid: @Composable (Modifier) -> Unit = { m ->
        Column(m, Arrangement.spacedBy(12.dp)) {
            charts.chunked(2).forEach { pair ->
                Row(Modifier.weight(1f), Arrangement.spacedBy(12.dp)) {
                    pair.forEach { it(Modifier.weight(1f).fillMaxHeight()) }
                }
            }
        }
    }
    if (wide) Row(modifier.fillMaxSize(), Arrangement.spacedBy(12.dp)) {
        grid(Modifier.weight(1.75f).fillMaxHeight())
        Column(
            Modifier.weight(1f).fillMaxHeight().glass(CardShape, LocalLook.current.card)
                .padding(horizontal = 20.dp, vertical = 14.dp),
            Arrangement.SpaceEvenly,
        ) { TopApps(i) }
    } else Column(modifier.fillMaxSize(), Arrangement.spacedBy(12.dp)) {
        grid(Modifier.weight(1f).fillMaxWidth())
        Column(
            Modifier.fillMaxWidth().glass(CardShape, LocalLook.current.card).padding(20.dp),
            Arrangement.spacedBy(8.dp),
        ) { TopApps(i) }
    }
}

@Composable
private fun TopApps(i: SystemInfo?) {
    Ranking("Más CPU", i?.topCpu) { if (it < 10) "%.1f%%".format(it) else "${it.toInt()}%" }
    Ranking("Más memoria", i?.topRam) { if (it >= 1) "%.1f GB".format(it) else "${(it * 1024).toInt()} MB" }
}

@Composable
private fun Ranking(title: String, rows: List<Usage>?, format: (Double) -> String) {
    val look = LocalLook.current
    Label(title, 13.sp, color = look.soft, weight = FontWeight.SemiBold)
    if (rows.isNullOrEmpty()) Label("Midiendo…", 15.sp)
    else rows.forEach {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
            Label(it.name, 15.sp, Modifier.weight(1f))
            Label(format(it.value), 15.sp, weight = FontWeight.Medium)
        }
    }
}

/** Ultimos 5 minutos; la escala es fija para que las graficas sean comparables. */
@Composable
private fun Chart(name: String, value: String?, note: String?, data: List<Float?>?, max: Float, modifier: Modifier) {
    val look = LocalLook.current
    Column(modifier.glass(CardShape, look.card).padding(horizontal = 18.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Label(name, 14.sp, color = look.soft)
            if (note != null) Label(note, 13.sp, color = look.soft)
        }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Label(value ?: "–", 22.sp, weight = FontWeight.Medium)
            Label("5 min", 12.sp, color = look.soft)
        }
        Spacer(Modifier.height(4.dp))
        Spacer(Modifier.fillMaxWidth().weight(1f).drawBehind {
            drawLine(look.track, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx())
            drawLine(look.track, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
            // La ultima muestra queda a la derecha; lo que falta, vacio a la izquierda.
            val points = data.orEmpty().takeLast(Samples)
            val step = size.width / (Samples - 1)
            val first = Samples - points.size
            val spots = points.mapIndexedNotNull { n, v ->
                v?.let { Offset((first + n) * step, size.height * (1 - (it / max).coerceIn(0f, 1f))) }
            }
            if (spots.size > 1) {
                val line = Path().apply {
                    moveTo(spots[0].x, spots[0].y)
                    spots.drop(1).forEach { lineTo(it.x, it.y) }
                }
                val area = Path().apply {
                    addPath(line)
                    lineTo(spots.last().x, size.height)
                    lineTo(spots[0].x, size.height)
                    close()
                }
                drawPath(area, look.ink.copy(alpha = .13f))
                drawPath(line, look.ink, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        })
    }
}

private const val Samples = 150

// ---------- Widgets ----------

/** Imagenes de los widgets del escritorio de la Mac: solo para ver. */
@Composable
fun WidgetsPage(model: MacModel, modifier: Modifier) = BoxWithConstraints(modifier.fillMaxSize(), Alignment.Center) {
    val sheet = model.widgets
    val message = when {
        sheet == null -> "Cargando widgets…"
        sheet.problem == "permiso" -> "Falta el permiso de Grabación de pantalla en la Mac"
        sheet.problem != null -> "No se pudieron leer los widgets"
        sheet.widgets.isEmpty() -> "Agrega widgets al escritorio de tu Mac y aparecerán aquí"
        else -> null
    }
    if (message != null) {
        Label(message, 17.sp, color = LocalLook.current.soft, lines = 3)
        return@BoxWithConstraints
    }
    val shown = sheet!!.widgets
    // El mayor tamano que cabe probando 1, 2, 3... por fila, entre .85x y 1.7x.
    val w = shown.maxOf { it.width }
    val h = shown.maxOf { it.height }
    val scale = (1..shown.size).maxOf { columns ->
        val rows = (shown.size + columns - 1) / columns
        minOf((maxWidth.value - 20 * (columns - 1)) / (w * columns), (maxHeight.value - 20 * (rows - 1)) / (h * rows))
    }.coerceIn(minOf(.85f, maxWidth.value / w), 1.7f)
    FlowRow(
        Modifier.verticalScroll(rememberScrollState()),
        Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally), Arrangement.spacedBy(20.dp),
    ) {
        shown.forEach {
            Image(it.image, "Widget de la Mac", Modifier.size((it.width * scale).dp, (it.height * scale).dp))
        }
    }
}
