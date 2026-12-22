package io.github.minepacman.monitormac

import android.appwidget.AppWidgetProviderInfo
import android.os.Bundle
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.kyant.shapes.RoundedRectangle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Lo que solo la actividad puede pedirle al sistema. */
class Asks(val calendar: () -> Unit, val notices: () -> Unit, val add: (AppWidgetProviderInfo) -> Unit)

private val Red = Color(0xFFFF3B30)
private val Time = DateTimeFormatter.ofPattern("H:mm")
private val Weekday = DateTimeFormatter.ofPattern("EEE d", Locale.forLanguageTag("es-MX"))

@Composable
fun WidgetsPage(phone: PhoneModel, asks: Asks, wide: Boolean, modifier: Modifier) {
    var picking by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    if (picking) {
        Picker(phone, modifier, { picking = false }) { picking = false; asks.add(it) }
        return
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val full = maxHeight
        val column = if (wide) (maxWidth - 14.dp) / 2 else maxWidth
        Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(14.dp)) {
            // Con widgets debajo se asoma su borde, para que se note que hay mas.
            val tall = if (phone.widgets.isEmpty()) full - 58.dp else full - 84.dp
            if (wide) Row(Modifier.height(tall), Arrangement.spacedBy(14.dp)) {
                Agenda(phone, asks, Modifier.width(column).fillMaxSize())
                Messages(phone, asks, Modifier.width(column).fillMaxSize())
            } else {
                Agenda(phone, asks, Modifier.fillMaxWidth().heightIn(min = 220.dp))
                Messages(phone, asks, Modifier.fillMaxWidth().heightIn(min = 220.dp))
            }
            if (phone.widgets.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                phone.widgets.forEach { id -> key(id) { Hosted(phone, id, column, full, editing) } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton("Agregar widget") { picking = true }
                if (phone.widgets.isNotEmpty()) TextButton(if (editing) "Listo" else "Quitar widgets") { editing = !editing }
            }
        }
    }
}

@Composable
private fun TextButton(text: String, onClick: () -> Unit) =
    GlassButton(text, onClick, Modifier.height(44.dp)) {
        Label(text, 15.sp, Modifier.padding(horizontal = 20.dp), weight = FontWeight.Medium)
    }

@Composable
private fun Card(title: String, modifier: Modifier, content: @Composable () -> Unit) {
    val look = LocalLook.current
    Column(modifier.glass(CardShape, look.card).padding(horizontal = 20.dp, vertical = 14.dp), Arrangement.spacedBy(9.dp)) {
        Label(title, 13.sp, color = look.soft, weight = FontWeight.SemiBold)
        content()
    }
}

@Composable
private fun Agenda(phone: PhoneModel, asks: Asks, modifier: Modifier) = Card("Próximas reuniones", modifier) {
    val look = LocalLook.current
    when {
        !phone.canCalendar -> {
            Label("Muestra aquí el calendario de este teléfono. Solo se lee.", 16.sp, lines = 3)
            TextButton("Permitir calendario", asks.calendar)
        }
        phone.meetings.isEmpty() -> Label("Nada en los próximos 7 días", 17.sp)
        else -> Fit(phone.meetings, 46.dp) { m ->
            Row(Modifier.height(46.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Box(Modifier.size(4.dp, 36.dp).background(Color(m.color).copy(alpha = 1f), CircleShape))
                Column(Modifier.weight(1f)) {
                    Label(m.title, 16.sp, weight = FontWeight.Medium)
                    Label(listOfNotNull(span(m), m.call).joinToString(" · "), 13.sp, color = look.soft)
                }
                Label(until(m, phone.now), 14.sp, weight = FontWeight.SemiBold,
                    color = if (m.begin - phone.now < 300_000) look.ink else look.soft)
            }
        }
    }
}

@Composable
private fun Messages(phone: PhoneModel, asks: Asks, modifier: Modifier) = Card("Avisos", modifier) {
    val look = LocalLook.current
    if (!phone.canNotices && Inbox.service == null) {
        Label("Muestra los avisos de Slack, Gmail y tus widgets. Solo se leen y no salen del teléfono.", 16.sp, lines = 4)
        TextButton("Permitir avisos", asks.notices)
        return@Card
    }
    val notices = Inbox.notices
    Row(Modifier.padding(top = 10.dp), Arrangement.spacedBy(16.dp)) {
        phone.apps.take(6).forEach { app ->
            Bouncing(Inbox.rings[app] ?: 0, notices.any { it.app == app }, 13.dp) {
                Image(phone.icon(app)!!, null, Modifier.size(46.dp))
            }
        }
    }
    if (notices.isEmpty()) Label("Sin avisos pendientes", 17.sp)
    else Fit(notices, 42.dp) { n ->
        Row(Modifier.height(42.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            phone.icon(n.app)?.let { Image(it, null, Modifier.size(24.dp)) }
            Column(Modifier.weight(1f)) {
                Label(n.title, 15.sp, weight = FontWeight.Medium)
                if (n.text.isNotBlank()) Label(n.text, 13.sp, color = look.soft)
            }
            Label(clockTime(n.time), 13.sp, color = look.soft)
        }
    }
}

/** Solo las filas que caben enteras; en vertical, hasta cinco. */
@Composable
private fun <T> Fit(rows: List<T>, height: Dp, row: @Composable (T) -> Unit) = BoxWithConstraints {
    val gap = 8.dp
    val room = if (constraints.hasBoundedHeight) ((maxHeight + gap) / (height + gap)).toInt().coerceAtLeast(1) else 5
    Column(verticalArrangement = Arrangement.spacedBy(gap)) { rows.take(room).forEach { row(it) } }
}

/** Puntito rojo si hay algo pendiente, y tres rebotes como en el Dock al llegar algo nuevo. */
@Composable
fun Bouncing(rings: Int, dot: Boolean, dotSize: Dp, content: @Composable () -> Unit) {
    val still = LocalLook.current.still
    val lift = remember { Animatable(0f) }
    val first = remember { rings }
    LaunchedEffect(rings) {
        if (rings == first || still) return@LaunchedEffect
        repeat(3) {
            lift.animateTo(1f, tween(280, easing = LinearOutSlowInEasing))
            lift.animateTo(0f, tween(260, easing = FastOutLinearInEasing))
        }
    }
    Box(Modifier.graphicsLayer { translationY = -lift.value * size.height * .42f }) {
        content()
        if (dot) Box(Modifier.align(Alignment.TopEnd).offset(dotSize / 3, -dotSize / 3).size(dotSize)
            .background(Red, CircleShape).border(1.dp, Color.White, CircleShape))
    }
}

/** Recordatorio en cualquier pagina cuando una reunion esta por empezar. */
@Composable
fun MeetingSoon(m: Meeting, now: Long, modifier: Modifier) {
    val minutes = (m.begin - now + 59_999) / 60_000
    val lead = if (minutes > 0) "En $minutes min" else "Ahora"
    Row(modifier.background(Color(0xFF0B57D0), CircleShape).padding(horizontal = 18.dp, vertical = 9.dp),
        Arrangement.spacedBy(8.dp)) {
        Label(listOfNotNull(lead, m.call).joinToString(" · "), 15.sp, color = Color.White, weight = FontWeight.SemiBold)
        Label(m.title, 15.sp, Modifier.weight(1f, fill = false), Color.White)
    }
}

/** Un widget real de Android, dibujado por su propia app. */
@Composable
private fun Hosted(phone: PhoneModel, id: Int, width: Dp, full: Dp, editing: Boolean) {
    val info = phone.info(id) ?: return
    val density = LocalContext.current.resources.displayMetrics.density
    val height = (info.minHeight / density).dp.coerceIn(if (info.resizeMode and AppWidgetProviderInfo.RESIZE_VERTICAL != 0) 200.dp else 90.dp, maxOf(full, 200.dp))
    Box(Modifier.size(width, height).clip(RoundedRectangle(24.dp))) {
        AndroidView({ c ->
            phone.host.createView(c, id, info).apply {
                updateAppWidgetSize(Bundle(), width.value.toInt(), height.value.toInt(), width.value.toInt(), height.value.toInt())
            }
        }, Modifier.fillMaxSize())
        if (editing) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .55f)), Alignment.Center) {
            TextButton("Quitar") { phone.remove(id) }
        }
    }
}

@Composable
private fun Picker(phone: PhoneModel, modifier: Modifier, onClose: () -> Unit, onPick: (AppWidgetProviderInfo) -> Unit) {
    BackHandler(onBack = onClose)
    val packages = LocalContext.current.packageManager
    val all = remember {
        phone.manager.installedProviders
            .filter { it.widgetCategory and AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN != 0 }
            .map { info ->
                val app = try {
                    packages.getApplicationLabel(packages.getApplicationInfo(info.provider.packageName, 0)).toString()
                } catch (_: Exception) { info.provider.packageName }
                Triple(app, info.loadLabel(packages).orEmpty(), info)
            }.sortedWith(compareBy({ it.third.provider.packageName !in Inbox.Work }, { it.first.lowercase() }, { it.second }))
    }
    Column(modifier.fillMaxSize(), Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Label("Elige un widget", 20.sp, weight = FontWeight.SemiBold)
            TextButton("Cancelar", onClose)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().glass(CardShape, LocalLook.current.card).padding(horizontal = 20.dp)) {
            items(all) { (app, name, info) ->
                Row(Modifier.fillMaxWidth().clickable { onPick(info) }.padding(vertical = 10.dp),
                    Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                    val icon = remember(info) { phone.icon(info.provider.packageName) }
                    if (icon != null) Image(icon, null, Modifier.size(34.dp))
                    Column {
                        Label(name, 16.sp, weight = FontWeight.Medium)
                        Label(app, 13.sp, color = LocalLook.current.soft)
                    }
                }
            }
        }
    }
}

private fun at(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
private fun clockTime(ms: Long) = at(ms).format(if (DateUtils.isToday(ms)) Time else Weekday)

private fun span(m: Meeting): String {
    val day = at(m.begin).toLocalDate()
    val prefix = when (day) {
        LocalDate.now() -> ""
        LocalDate.now().plusDays(1) -> "Mañana, "
        else -> at(m.begin).format(Weekday).replaceFirstChar { it.uppercase() } + ", "
    }
    return prefix + at(m.begin).format(Time) + " a " + at(m.end).format(Time)
}

private fun until(m: Meeting, now: Long): String {
    val minutes = (m.begin - now + 59_999) / 60_000
    return when {
        minutes <= 0 -> "Ahora"
        minutes < 60 -> "en $minutes min"
        minutes < 12 * 60 -> "en ${minutes / 60} h" + if (minutes % 60 > 0) " ${minutes % 60} min" else ""
        else -> ""
    }
}
