package io.github.minepacman.monitormac

import android.Manifest
import android.app.Application
import android.app.Notification
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// Todo lo de este archivo se lee en el telefono y no sale de el: ni a la Mac ni a internet.

class Meeting(val title: String, val begin: Long, val end: Long, val call: String?, val color: Int)

data class Notice(val key: String, val app: String, val title: String, val text: String, val time: Long)

/** Avisos pendientes de las apps vigiladas. Solo se leen: nunca se descartan ni se responden. */
object Inbox {
    val Work = listOf("com.Slack", "com.google.android.gm", "com.google.android.calendar")
    var notices by mutableStateOf<List<Notice>>(emptyList())
        private set
    /** Cuantas veces ha llegado algo nuevo a cada app: cada cambio hace rebotar su icono. */
    var rings by mutableStateOf<Map<String, Int>>(emptyMap())
        private set
    var watched = Work.toSet()
        set(value) {
            if (field == value) return
            field = value
            service?.refresh(false)
        }
    var service by mutableStateOf<Notices?>(null)

    fun update(new: List<Notice>, ring: Boolean) {
        if (ring) new.filter { n -> notices.none { it.key == n.key && it.text == n.text } }
            .map { it.app }.distinct().forEach { rings = rings + (it to (rings[it] ?: 0) + 1) }
        notices = new
    }
}

class Notices : NotificationListenerService() {
    override fun onListenerConnected() {
        Inbox.service = this
        refresh(false)
    }

    override fun onListenerDisconnected() {
        Inbox.service = null
        Inbox.update(emptyList(), false)
    }

    override fun onNotificationPosted(n: StatusBarNotification) {
        if (n.packageName in Inbox.watched) refresh(true)
    }

    override fun onNotificationRemoved(n: StatusBarNotification) {
        if (n.packageName in Inbox.watched) refresh(false)
    }

    fun refresh(ring: Boolean) {
        val all = try {
            activeNotifications.orEmpty().filter { it.packageName in Inbox.watched && !it.isOngoing }
        } catch (_: RuntimeException) {
            return                         // el sistema aun no termina de conectar
        }
        // El resumen de un grupo repite a sus mensajes: solo cuenta si viene sin ellos.
        val shown = all.filter { n ->
            n.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 ||
                all.none { it !== n && it.groupKey == n.groupKey }
        }
        Inbox.update(shown.sortedByDescending { it.postTime }.map {
            val e = it.notification.extras
            Notice(it.key, it.packageName,
                e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty(),
                e.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty(), it.postTime)
        }, ring)
    }
}

class PhoneModel(private val app: Application) : AndroidViewModel(app) {
    var now by mutableLongStateOf(System.currentTimeMillis())
        private set
    var meetings by mutableStateOf<List<Meeting>>(emptyList())
        private set
    var canCalendar by mutableStateOf(false)
        private set
    var canNotices by mutableStateOf(false)
        private set
    val manager: AppWidgetManager = AppWidgetManager.getInstance(app)
    val host = AppWidgetHost(app, 1)
    private val memory = app.getSharedPreferences("panel", 0)
    var widgets by mutableStateOf(
        memory.getString("widgets", "")!!.split(",").mapNotNull { it.toIntOrNull() }
            .filter { manager.getAppWidgetInfo(it) != null })
        private set
    private val icons = HashMap<String, ImageBitmap?>()
    private val changed = Channel<Unit>(Channel.CONFLATED)

    init {
        // Limpia los que quedaron a medias al agregarlos.
        host.appWidgetIds.filter { it !in widgets }.forEach(host::deleteAppWidgetId)
        watchApps()
    }

    /** La reunion que empieza en 5 minutos o menos, o que empezo hace menos de 2. */
    val soon get() = meetings.firstOrNull { it.begin - now in -120_000L..300_000L }

    /** Relee al cambiar el calendario y al empezar cada minuto; nada mas. */
    suspend fun watch() {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(self: Boolean) { changed.trySend(Unit) }
        }
        var watching = false
        try {
            while (true) {
                canCalendar = app.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
                canNotices = app.packageName in NotificationManagerCompat.getEnabledListenerPackages(app)
                now = System.currentTimeMillis()
                if (canCalendar) {
                    if (!watching) app.contentResolver.registerContentObserver(CalendarContract.CONTENT_URI, true, observer)
                    watching = true
                    meetings = withContext(Dispatchers.IO) { readMeetings(now) }
                }
                withTimeoutOrNull(60_020 - System.currentTimeMillis() % 60_000) { changed.receive() }
            }
        } finally {
            if (watching) app.contentResolver.unregisterContentObserver(observer)
        }
    }

    fun recheck() { changed.trySend(Unit) }

    private fun readMeetings(from: Long): List<Meeting> {
        val i = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath("$from").appendPath("${from + 7 * 86_400_000L}").build()
        val columns = arrayOf("title", "begin", "end", "eventLocation", "description", "displayColor")
        // Sin eventos de todo el dia, cancelados, rechazados ni de calendarios ocultos.
        val filter = "visible = 1 AND allDay = 0 AND ifnull(eventStatus, 1) != 2 AND ifnull(selfAttendeeStatus, 0) != 2"
        val found = ArrayList<Meeting>()
        try {
            app.contentResolver.query(i, columns, filter, null, "begin ASC")?.use { c ->
                while (c.moveToNext() && found.size < 12) {
                    val place = c.getString(3).orEmpty() + " " + c.getString(4).orEmpty()
                    val m = Meeting(c.getString(0)?.takeIf { it.isNotBlank() } ?: "Sin título",
                        c.getLong(1), c.getLong(2), Calls.firstOrNull { it.first in place }?.second, c.getInt(5))
                    // El mismo evento puede estar en dos calendarios.
                    if (m.end > from && found.none { it.title == m.title && it.begin == m.begin }) found += m
                }
            }
        } catch (_: RuntimeException) {      // permiso retirado o calendario no disponible
        }
        return found
    }

    fun icon(name: String) = icons.getOrPut(name) {
        try {
            app.packageManager.getApplicationIcon(name).toBitmap(144, 144).asImageBitmap()
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    // ---------- Widgets de Android ----------

    fun info(id: Int): AppWidgetProviderInfo? = manager.getAppWidgetInfo(id)

    fun keep(id: Int) = save(widgets + id)

    fun remove(id: Int) {
        host.deleteAppWidgetId(id)
        save(widgets - id)
    }

    private fun save(ids: List<Int>) {
        widgets = ids
        memory.edit().putString("widgets", ids.joinToString(",")).apply()
        watchApps()
    }

    private fun watchApps() {
        Inbox.watched = (Inbox.Work + widgets.mapNotNull { info(it)?.provider?.packageName }).toSet()
    }

    /** Apps con icono en la pagina: las del trabajo instaladas y las de tus widgets. */
    val apps get() = (Inbox.Work + widgets.mapNotNull { info(it)?.provider?.packageName })
        .distinct().filter { icon(it) != null }
}

private val Calls = listOf("meet.google.com" to "Meet", "zoom.us" to "Zoom", "teams.microsoft.com" to "Teams", "teams.live.com" to "Teams")

fun listenerName(c: Context) = ComponentName(c, Notices::class.java)
